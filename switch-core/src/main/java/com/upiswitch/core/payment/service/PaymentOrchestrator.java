package com.upiswitch.core.payment.service;

import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import com.upiswitch.contracts.dto.psp.VpaResolveRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.contracts.enums.VpaStatus;
import com.upiswitch.core.config.ReversalRetryProperties;
import com.upiswitch.core.config.StatusCheckProperties;
import com.upiswitch.core.gateway.DownstreamExecutor;
import com.upiswitch.core.gateway.DownstreamResult;
import com.upiswitch.core.payment.exception.IdempotencyConflictException;
import com.upiswitch.core.payment.exception.InvalidPaymentRequestException;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.support.RrnGenerator;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import com.upiswitch.core.registry.psp.PspEntry;
import com.upiswitch.core.registry.psp.PspRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;

import static com.upiswitch.core.payment.support.PaymentIdentifiers.defaultIfBlank;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.extractBankCode;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.extractHandle;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.isSameAccount;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.isValidResolvedPayee;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.normalizeUpper;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.truncate;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentOrchestrator {

    private final PaymentTransactionService transactionService;
    private final RrnGenerator rrnGenerator;
    private final PspRegistry pspRegistry;
    private final CbsRegistry cbsRegistry;
    private final DownstreamExecutor downstreamExecutor;
    private final ReversalRetryProperties reversalRetryProperties;
    private final StatusCheckProperties statusCheckProperties;

    public OrchestrationResult processPay(PaymentRequest request) {
        String txnId = request.txnId().trim();
        if (request.payer().vpa().trim().equalsIgnoreCase(request.payeeVpa().trim())) {
            throw new InvalidPaymentRequestException(txnId, "Payer VPA and payee VPA cannot be identical");
        }

        Optional<PaymentTransaction> existing = transactionService.findById(txnId);
        if (existing.isPresent()) {
            return handleExisting(existing.get(), request);
        }

        PaymentTransaction txn;
        try {
            txn = transactionService.createInitiated(request, rrnGenerator.nextRrn());
        } catch (DataIntegrityViolationException ex) {
            PaymentTransaction winner = transactionService.findById(txnId).orElseThrow(() -> ex);
            return handleExisting(winner, request);
        }

        txn = runOrchestration(txn);
        return new OrchestrationResult(transactionService.toResponse(txn), false);
    }

    public PaymentResponse getStatus(String txnId) {
        PaymentTransaction txn = transactionService.findById(txnId.trim())
                .orElseThrow(() -> new PaymentNotFoundException(txnId));
        return transactionService.toResponse(txn);
    }

    private OrchestrationResult handleExisting(PaymentTransaction existing, PaymentRequest incoming) {
        if (!transactionService.matchesCoreFields(existing, incoming)) {
            throw new IdempotencyConflictException(
                    existing.getTxnId(),
                    ResponseCode.IDEMPOTENCY_CONFLICT.getDefaultMessage());
        }
        return new OrchestrationResult(transactionService.toResponse(existing), true);
    }

    private PaymentTransaction runOrchestration(PaymentTransaction txn) {
        String handle = extractHandle(txn.getPayeeVpa());
        Optional<PspEntry> payeePspOpt = pspRegistry.findActive(handle);
        if (payeePspOpt.isEmpty()) {
            return updateState(txn, DetailedState.ROUTING_FAILED,
                    ResponseCode.UNKNOWN_PSP_HANDLE.getCode(),
                    "Unknown or suspended PSP handle: " + handle);
        }

        String payerBankCode = extractBankCode(txn.getPayerIfsc());
        Optional<CbsEntry> payerCbsOpt = cbsRegistry.findActive(payerBankCode);
        if (payerCbsOpt.isEmpty()) {
            return updateState(txn, DetailedState.ROUTING_FAILED,
                    ResponseCode.UNKNOWN_BANK_IFSC.getCode(),
                    "Unknown or suspended payer bank: " + payerBankCode);
        }

        txn = resolvePayee(txn, payeePspOpt.get());
        if (txn.getDetailedState() != DetailedState.INITIATED) {
            return txn;
        }

        String payeeBankCode = extractBankCode(txn.getPayeeIfsc());
        Optional<CbsEntry> payeeCbsOpt = cbsRegistry.findActive(payeeBankCode);
        if (payeeCbsOpt.isEmpty()) {
            return updateState(txn, DetailedState.ROUTING_FAILED,
                    ResponseCode.UNKNOWN_BANK_IFSC.getCode(),
                    "Unknown or suspended payee bank: " + payeeBankCode);
        }

        if (isSameAccount(txn)) {
            return updateState(txn, DetailedState.REJECTED,
                    ResponseCode.INVALID_REQUEST.getCode(),
                    "Payer and payee resolve to the same bank account");
        }

        txn = executeDebit(txn, payerCbsOpt.get());
        if (txn.getDetailedState() != DetailedState.DEBITED) {
            return txn;
        }

        return executeCredit(txn, payerCbsOpt.get(), payeeCbsOpt.get());
    }

    private PaymentTransaction resolvePayee(PaymentTransaction txn, PspEntry payeePsp) {
        DownstreamResult<VpaResolveResponse> result = downstreamExecutor.resolveVpa(
                txn.getTxnId(),
                payeePsp,
                new VpaResolveRequest(txn.getTxnId(), txn.getPayeeVpa()));

        return switch (result) {
            case DownstreamResult.Ok<VpaResolveResponse> ok -> {
                VpaResolveResponse body = ok.body();
                if (body.status() == VpaStatus.NOT_FOUND) {
                    yield updateState(txn, DetailedState.VPA_FAILED,
                            ResponseCode.PAYEE_VPA_NOT_FOUND.getCode(),
                            defaultIfBlank(body.responseMessage(),
                                    ResponseCode.PAYEE_VPA_NOT_FOUND.getDefaultMessage()));
                }
                if (body.status() == VpaStatus.INACTIVE) {
                    yield updateState(txn, DetailedState.VPA_FAILED,
                            ResponseCode.PAYEE_VPA_INACTIVE.getCode(),
                            defaultIfBlank(body.responseMessage(),
                                    ResponseCode.PAYEE_VPA_INACTIVE.getDefaultMessage()));
                }
                if (body.status() != VpaStatus.ACTIVE || !isValidResolvedPayee(body)) {
                    yield updateState(txn, DetailedState.VPA_FAILED,
                            ResponseCode.PSP_UNAVAILABLE.getCode(),
                            "Payee PSP returned invalid account details");
                }
                txn.setPayeeAccountNumber(body.accountNumber().trim());
                txn.setPayeeIfsc(normalizeUpper(body.ifsc()));
                txn.setPayeeName(body.holderName().trim());
                yield transactionService.saveState(txn);
            }
            case DownstreamResult.ClientError<VpaResolveResponse> ce -> {
                ResponseCode code = ce.httpStatus() == 404
                        ? ResponseCode.PAYEE_VPA_NOT_FOUND
                        : ResponseCode.PSP_UNAVAILABLE;
                yield updateState(txn, DetailedState.VPA_FAILED, code.getCode(), code.getDefaultMessage());
            }
            case DownstreamResult.ConnectFailure<VpaResolveResponse> _ ->
                updateState(txn, DetailedState.VPA_FAILED,
                        ResponseCode.PSP_UNAVAILABLE.getCode(),
                        ResponseCode.PSP_UNAVAILABLE.getDefaultMessage());
            case DownstreamResult.Ambiguous<VpaResolveResponse> _ ->
                updateState(txn, DetailedState.VPA_FAILED,
                        ResponseCode.PSP_UNAVAILABLE.getCode(),
                        ResponseCode.PSP_UNAVAILABLE.getDefaultMessage());
        };
    }

    private PaymentTransaction executeDebit(PaymentTransaction txn, CbsEntry payerCbs) {
        txn.setNextStatusCheckAt(computePreCallTimeoutLease(payerCbs));
        txn = updateState(txn, DetailedState.DEBIT_PENDING, null, null);

        DownstreamResult<CbsTxnResponse> result = downstreamExecutor.debit(
                txn.getTxnId(),
                payerCbs,
                new CbsDebitRequest(
                        txn.getTxnId(),
                        txn.getRrn(),
                        txn.getPayerAccountNumber(),
                        txn.getPayerIfsc(),
                        txn.getAmountPaise(),
                        txn.getCurrency(),
                        txn.getPayeeVpa(),
                        txn.getNote(),
                        Instant.now()));

        return switch (result) {
            case DownstreamResult.Ok<CbsTxnResponse> ok -> {
                CbsTxnResponse body = ok.body();
                txn.setNextStatusCheckAt(null);
                if (body.status() == CbsTxnStatus.SUCCESS) {
                    txn.setDebitCbsRefId(body.cbsRefId());
                    txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                    yield updateState(txn, DetailedState.DEBITED,
                            ResponseCode.SUCCESS.getCode(), "Debit completed");
                }
                yield updateState(txn, DetailedState.DEBIT_FAILED,
                        defaultIfBlank(body.responseCode(), ResponseCode.DEBIT_DECLINED.getCode()),
                        defaultIfBlank(body.responseMessage(), ResponseCode.DEBIT_DECLINED.getDefaultMessage()));
            }
            case DownstreamResult.ClientError<CbsTxnResponse> _ -> {
                txn.setNextStatusCheckAt(null);
                yield updateState(txn, DetailedState.DEBIT_FAILED,
                        ResponseCode.DEBIT_DECLINED.getCode(),
                        ResponseCode.DEBIT_DECLINED.getDefaultMessage());
            }
            case DownstreamResult.ConnectFailure<CbsTxnResponse> _ -> {
                txn.setNextStatusCheckAt(null);
                yield updateState(txn, DetailedState.DEBIT_FAILED,
                        ResponseCode.CBS_UNREACHABLE.getCode(),
                        ResponseCode.CBS_UNREACHABLE.getDefaultMessage());
            }
            case DownstreamResult.Ambiguous<CbsTxnResponse> _ -> {
                log.warn("Ambiguous debit outcome for txnId={}; running immediate status check", txn.getTxnId());
                yield resolveAmbiguousDebitInline(txn, payerCbs);
            }
        };
    }

    private PaymentTransaction resolveAmbiguousDebitInline(PaymentTransaction txn, CbsEntry payerCbs) {
        if (txn.getStatusCheckStartedAt() == null) {
            txn.setStatusCheckStartedAt(Instant.now());
        }
        txn.setStatusCheckAttempts(1);
        txn.setNextStatusCheckAt(computeStatusCheckPreCallLease(payerCbs, 1));
        txn = updateState(txn, DetailedState.DEBIT_UNKNOWN,
                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());

        DownstreamResult<CbsTxnStatusResponse> statusResult = downstreamExecutor.checkTxnStatus(
                txn.getTxnId(),
                payerCbs,
                new CbsTxnStatusRequest(txn.getTxnId(), txn.getRrn(), CbsTxnOperation.DEBIT));

        if (statusResult instanceof DownstreamResult.Ok<CbsTxnStatusResponse> ok) {
            CbsTxnStatusResponse body = ok.body();
            switch (body.status()) {
                case SUCCESS -> {
                    txn.setDebitCbsRefId(body.cbsRefId());
                    txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                    log.info("Inline status check confirmed DEBIT SUCCESS for txnId={}; proceeding to credit",
                            txn.getTxnId());
                    return updateState(txn, DetailedState.DEBITED,
                            ResponseCode.SUCCESS.getCode(), "Debit confirmed via status check");
                }
                case FAILED -> {
                    txn.setNextStatusCheckAt(null);
                    return updateState(txn, DetailedState.DEBIT_FAILED,
                            defaultIfBlank(body.responseCode(), ResponseCode.DEBIT_DECLINED.getCode()),
                            defaultIfBlank(body.responseMessage(), ResponseCode.DEBIT_DECLINED.getDefaultMessage()));
                }
                case PENDING, NOT_FOUND -> log.info(
                        "Inline status check for DEBIT txnId={} returned {}; scheduling background reconciliation",
                        txn.getTxnId(), body.status());
            }
        } else {
            log.warn("Inline status check for DEBIT txnId={} unresolved; scheduling background reconciliation",
                    txn.getTxnId());
        }

        scheduleNextStatusCheck(txn);
        return updateState(txn, DetailedState.DEBIT_UNKNOWN,
                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());
    }

    private PaymentTransaction executeCredit(PaymentTransaction txn, CbsEntry payerCbs, CbsEntry payeeCbs) {
        txn.setNextStatusCheckAt(computePreCallTimeoutLease(payeeCbs));
        txn = updateState(txn, DetailedState.CREDIT_PENDING, null, null);

        DownstreamResult<CbsTxnResponse> result = downstreamExecutor.credit(
                txn.getTxnId(),
                payeeCbs,
                new CbsCreditRequest(
                        txn.getTxnId(),
                        txn.getRrn(),
                        txn.getPayeeAccountNumber(),
                        txn.getPayeeIfsc(),
                        txn.getAmountPaise(),
                        txn.getCurrency(),
                        txn.getPayerVpa(),
                        txn.getNote(),
                        Instant.now()));

        return switch (result) {
            case DownstreamResult.Ok<CbsTxnResponse> ok -> {
                CbsTxnResponse body = ok.body();
                if (body.status() == CbsTxnStatus.SUCCESS) {
                    txn.setCreditCbsRefId(body.cbsRefId());
                    txn.setNextStatusCheckAt(null);
                    yield updateState(txn, DetailedState.COMPLETED,
                            ResponseCode.SUCCESS.getCode(),
                            ResponseCode.SUCCESS.getDefaultMessage());
                }
                String failCode = defaultIfBlank(body.responseCode(), ResponseCode.CREDIT_DECLINED.getCode());
                String failMsg = defaultIfBlank(body.responseMessage(),
                        ResponseCode.CREDIT_DECLINED.getDefaultMessage());
                txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                txn = updateState(txn, DetailedState.CREDIT_FAILED, failCode, failMsg);
                yield executeAutoReversal(txn, payerCbs, failCode, failMsg);
            }
            case DownstreamResult.ClientError<CbsTxnResponse> _ -> {
                txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                txn = updateState(txn, DetailedState.CREDIT_FAILED,
                        ResponseCode.CREDIT_DECLINED.getCode(),
                        ResponseCode.CREDIT_DECLINED.getDefaultMessage());
                yield executeAutoReversal(txn, payerCbs,
                        ResponseCode.CREDIT_DECLINED.getCode(),
                        ResponseCode.CREDIT_DECLINED.getDefaultMessage());
            }
            case DownstreamResult.ConnectFailure<CbsTxnResponse> _ -> {
                txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                txn = updateState(txn, DetailedState.CREDIT_FAILED,
                        ResponseCode.CBS_UNREACHABLE.getCode(),
                        ResponseCode.CBS_UNREACHABLE.getDefaultMessage());
                yield executeAutoReversal(txn, payerCbs,
                        ResponseCode.CBS_UNREACHABLE.getCode(),
                        ResponseCode.CBS_UNREACHABLE.getDefaultMessage());
            }
            case DownstreamResult.Ambiguous<CbsTxnResponse> _ -> {
                log.warn("Ambiguous credit outcome for txnId={}; running immediate status check", txn.getTxnId());
                yield resolveAmbiguousCreditInline(txn, payerCbs, payeeCbs);
            }
        };
    }

    private PaymentTransaction resolveAmbiguousCreditInline(
            PaymentTransaction txn,
            CbsEntry payerCbs,
            CbsEntry payeeCbs) {
        if (txn.getStatusCheckStartedAt() == null) {
            txn.setStatusCheckStartedAt(Instant.now());
        }
        txn.setStatusCheckAttempts(1);
        txn.setNextStatusCheckAt(computeStatusCheckPreCallLease(payeeCbs, 1));
        txn = updateState(txn, DetailedState.CREDIT_UNKNOWN,
                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());

        DownstreamResult<CbsTxnStatusResponse> statusResult = downstreamExecutor.checkTxnStatus(
                txn.getTxnId(),
                payeeCbs,
                new CbsTxnStatusRequest(txn.getTxnId(), txn.getRrn(), CbsTxnOperation.CREDIT));

        if (statusResult instanceof DownstreamResult.Ok<CbsTxnStatusResponse> ok) {
            CbsTxnStatusResponse body = ok.body();
            switch (body.status()) {
                case SUCCESS -> {
                    txn.setCreditCbsRefId(body.cbsRefId());
                    txn.setNextStatusCheckAt(null);
                    log.info("Inline status check confirmed CREDIT SUCCESS for txnId={} -> COMPLETED",
                            txn.getTxnId());
                    return updateState(txn, DetailedState.COMPLETED,
                            ResponseCode.SUCCESS.getCode(),
                            ResponseCode.SUCCESS.getDefaultMessage());
                }
                case FAILED -> {
                    String failCode = defaultIfBlank(body.responseCode(), ResponseCode.CREDIT_DECLINED.getCode());
                    String failMsg = defaultIfBlank(body.responseMessage(),
                            ResponseCode.CREDIT_DECLINED.getDefaultMessage());
                    txn.setNextStatusCheckAt(computeInFlightTransitionLease());
                    txn = updateState(txn, DetailedState.CREDIT_FAILED, failCode, failMsg);
                    return executeAutoReversal(txn, payerCbs, failCode, failMsg);
                }
                case PENDING, NOT_FOUND -> log.info(
                        "Inline status check for CREDIT txnId={} returned {}; scheduling background reconciliation",
                        txn.getTxnId(), body.status());
            }
        } else {
            log.warn("Inline status check for CREDIT txnId={} unresolved; scheduling background reconciliation",
                    txn.getTxnId());
        }

        scheduleNextStatusCheck(txn);
        return updateState(txn, DetailedState.CREDIT_UNKNOWN,
                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());
    }

    private PaymentTransaction executeAutoReversal(
            PaymentTransaction txn,
            CbsEntry payerCbs,
            String creditFailureCode,
            String creditFailureMessage) {
        String reason = truncate(creditFailureCode + ": " + creditFailureMessage,
                PaymentTransaction.MAX_REVERSAL_REASON_LENGTH);
        txn.setNextStatusCheckAt(null);
        txn.setReversalStatus(ReversalStatus.PENDING);
        txn.setReversalStatusCheckStartedAt(null);
        txn.setReversalReason(reason);
        txn.setReversalAttempts(1);
        txn.setNextReversalRetryAt(computePreCallLease(payerCbs, 1));
        txn = updateState(txn, DetailedState.REVERSAL_PENDING, creditFailureCode, creditFailureMessage);

        DownstreamResult<CbsTxnResponse> result = downstreamExecutor.reverse(
                txn.getTxnId(),
                payerCbs,
                new CbsReversalRequest(
                        txn.getTxnId(),
                        txn.getRrn(),
                        txn.getDebitCbsRefId(),
                        txn.getPayerAccountNumber(),
                        txn.getPayerIfsc(),
                        txn.getAmountPaise(),
                        txn.getCurrency(),
                        reason,
                        Instant.now()));

        return switch (result) {
            case DownstreamResult.Ok<CbsTxnResponse> ok -> {
                CbsTxnResponse body = ok.body();
                if (body.status() == CbsTxnStatus.SUCCESS) {
                    txn.setReversalCbsRefId(body.cbsRefId());
                    txn.setReversalStatus(ReversalStatus.SUCCESS);
                    txn.setNextReversalRetryAt(null);
                    yield updateState(txn, DetailedState.REVERSED, creditFailureCode, creditFailureMessage);
                }
                txn.setReversalStatus(ReversalStatus.FAILED);
                scheduleNextRetry(txn);
                yield updateState(txn, DetailedState.REVERSAL_FAILED,
                        ResponseCode.REVERSAL_FAILED.getCode(),
                        defaultIfBlank(body.responseMessage(), ResponseCode.REVERSAL_FAILED.getDefaultMessage()));
            }
            case DownstreamResult.ClientError<CbsTxnResponse> _ -> {
                txn.setReversalStatus(ReversalStatus.FAILED);
                scheduleNextRetry(txn);
                yield updateState(txn, DetailedState.REVERSAL_FAILED,
                        ResponseCode.REVERSAL_FAILED.getCode(),
                        ResponseCode.REVERSAL_FAILED.getDefaultMessage());
            }
            case DownstreamResult.ConnectFailure<CbsTxnResponse> _ -> {
                txn.setReversalStatus(ReversalStatus.FAILED);
                scheduleNextRetry(txn);
                yield updateState(txn, DetailedState.REVERSAL_FAILED,
                        ResponseCode.REVERSAL_FAILED.getCode(),
                        ResponseCode.REVERSAL_FAILED.getDefaultMessage());
            }
            case DownstreamResult.Ambiguous<CbsTxnResponse> _ -> {
                log.warn("Ambiguous reversal outcome for txnId={}; running immediate status check", txn.getTxnId());
                yield resolveAmbiguousReversalInline(txn, payerCbs, creditFailureCode, creditFailureMessage);
            }
        };
    }

    private PaymentTransaction resolveAmbiguousReversalInline(
            PaymentTransaction txn,
            CbsEntry payerCbs,
            String creditFailureCode,
            String creditFailureMessage) {
        txn.setReversalStatus(ReversalStatus.PENDING);
        if (txn.getReversalStatusCheckStartedAt() == null) {
            txn.setReversalStatusCheckStartedAt(Instant.now());
        }
        txn.setNextReversalRetryAt(computePreCallLease(payerCbs, txn.getReversalAttempts()));
        txn = updateState(txn, DetailedState.REVERSAL_UNKNOWN,
                ResponseCode.REVERSAL_FAILED.getCode(),
                "Reversal outcome ambiguous; running immediate status check");

        DownstreamResult<CbsTxnStatusResponse> statusResult = downstreamExecutor.checkTxnStatus(
                txn.getTxnId(),
                payerCbs,
                new CbsTxnStatusRequest(txn.getTxnId(), txn.getRrn(), CbsTxnOperation.REVERSAL));

        if (statusResult instanceof DownstreamResult.Ok<CbsTxnStatusResponse> ok) {
            CbsTxnStatusResponse body = ok.body();
            switch (body.status()) {
                case SUCCESS -> {
                    txn.setReversalCbsRefId(body.cbsRefId());
                    txn.setReversalStatus(ReversalStatus.SUCCESS);
                    txn.setReversalStatusCheckStartedAt(null);
                    txn.setNextReversalRetryAt(null);
                    log.info("Inline status check confirmed REVERSAL SUCCESS for txnId={} -> REVERSED",
                            txn.getTxnId());
                    return updateState(txn, DetailedState.REVERSED, creditFailureCode, creditFailureMessage);
                }
                case FAILED -> {
                    txn.setReversalStatus(ReversalStatus.FAILED);
                    txn.setReversalStatusCheckStartedAt(null);
                    scheduleNextRetry(txn);
                    log.info("Inline status check confirmed REVERSAL FAILED for txnId={}; scheduling retry",
                            txn.getTxnId());
                    return updateState(txn, DetailedState.REVERSAL_FAILED,
                            ResponseCode.REVERSAL_FAILED.getCode(),
                            defaultIfBlank(body.responseMessage(), ResponseCode.REVERSAL_FAILED.getDefaultMessage()));
                }
                case PENDING, NOT_FOUND -> log.info(
                        "Inline status check for REVERSAL txnId={} returned {}; scheduling background reconciliation",
                        txn.getTxnId(), body.status());
            }
        } else {
            log.warn("Inline status check for REVERSAL txnId={} unresolved; scheduling background reconciliation",
                    txn.getTxnId());
        }

        txn.setReversalStatus(ReversalStatus.PENDING);
        scheduleNextRetry(txn);
        return updateState(txn, DetailedState.REVERSAL_UNKNOWN,
                ResponseCode.REVERSAL_FAILED.getCode(),
                "Reversal outcome ambiguous; pending reconciliation");
    }

    private Instant computePreCallLease(CbsEntry payerCbs, int attempt) {
        long bufferMs = Math.max(0L, payerCbs.connectTimeoutMs()) + Math.max(0L, payerCbs.readTimeoutMs());
        long delayMs = reversalRetryProperties.backoffDelayMs(attempt) + bufferMs;
        return Instant.now().plusMillis(delayMs);
    }

    private void scheduleNextRetry(PaymentTransaction txn) {
        long delayMs = reversalRetryProperties.backoffDelayMs(txn.getReversalAttempts());
        txn.setNextReversalRetryAt(Instant.now().plusMillis(delayMs));
    }

    private Instant computePreCallTimeoutLease(CbsEntry cbsEntry) {
        long timeoutMs = Math.max(0L, cbsEntry.connectTimeoutMs()) + Math.max(0L, cbsEntry.readTimeoutMs());
        long delayMs = timeoutMs + Math.max(0L, statusCheckProperties.effectivePreCallLeaseBufferMs());
        return Instant.now().plusMillis(delayMs);
    }

    private Instant computeInFlightTransitionLease() {
        return Instant.now().plusMillis(Math.max(0L, statusCheckProperties.effectivePreCallLeaseBufferMs()));
    }

    private Instant computeStatusCheckPreCallLease(CbsEntry cbsEntry, int attempt) {
        long bufferMs = Math.max(0L, cbsEntry.connectTimeoutMs()) + Math.max(0L, cbsEntry.readTimeoutMs());
        long delayMs = statusCheckProperties.backoffDelayMs(attempt) + bufferMs;
        return Instant.now().plusMillis(delayMs);
    }

    private void scheduleNextStatusCheck(PaymentTransaction txn) {
        long delayMs = statusCheckProperties.backoffDelayMs(txn.getStatusCheckAttempts());
        txn.setNextStatusCheckAt(Instant.now().plusMillis(delayMs));
    }

    private PaymentTransaction updateState(
            PaymentTransaction txn,
            DetailedState state,
            String responseCode,
            String responseMessage) {
        txn.setDetailedState(state);
        txn.setResponseCode(responseCode);
        txn.setResponseMessage(responseMessage);
        return transactionService.saveState(txn);
    }
}
