package com.upiswitch.core.payment.scheduler;

import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.config.StatusCheckProperties;
import com.upiswitch.core.gateway.DownstreamExecutor;
import com.upiswitch.core.gateway.DownstreamResult;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import com.upiswitch.core.payment.service.PaymentTransactionService;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.upiswitch.core.payment.support.PaymentIdentifiers.defaultIfBlank;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.extractBankCode;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.truncate;

@Service
@RequiredArgsConstructor
@Slf4j
public class StatusCheckReconciliationService {

    private static final Set<DetailedState> STATUS_CHECK_STATES = Set.of(
            DetailedState.DEBIT_UNKNOWN,
            DetailedState.CREDIT_UNKNOWN);

    private static final int BATCH_SIZE = 50;

    private final PaymentTransactionRepository repository;
    private final PaymentTransactionService transactionService;
    private final CbsRegistry cbsRegistry;
    private final DownstreamExecutor downstreamExecutor;
    private final ReversalRetryService reversalRetryService;
    private final StatusCheckProperties properties;

    public int reconcileDueTransactions() {
        int maxAttempts = properties.effectiveMaxAttempts();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        promoteExpiredPending(
                DetailedState.DEBIT_PENDING,
                DetailedState.DEBIT_UNKNOWN,
                "Debit remained pending past lease; promoted for status check",
                now);
        promoteExpiredPending(
                DetailedState.CREDIT_PENDING,
                DetailedState.CREDIT_UNKNOWN,
                "Credit remained pending past lease; promoted for status check",
                now);
        int processed = recoverExpiredDebited(now);
        processed += recoverExpiredCreditFailed(now);

        List<PaymentTransaction> due = repository.findDueStatusChecks(
                STATUS_CHECK_STATES,
                now,
                PageRequest.of(0, BATCH_SIZE));

        for (PaymentTransaction txn : due) {
            try {
                reconcileOne(txn, maxAttempts);
                processed++;
            } catch (RuntimeException ex) {
                log.error("Unexpected error reconciling txnId={} state={}: {}",
                        txn.getTxnId(), txn.getDetailedState(), ex.getMessage(), ex);
            }
        }
        return processed;
    }

    private int recoverExpiredDebited(Instant now) {
        List<PaymentTransaction> expired = repository.findExpiredPending(
                DetailedState.DEBITED,
                now,
                PageRequest.of(0, BATCH_SIZE));

        int recovered = 0;
        for (PaymentTransaction txn : expired) {
            try {
                log.warn("DEBITED txnId={} remained idle past lease; auto-reversing", txn.getTxnId());
                handOffToReversal(
                        txn,
                        ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                        "Debit confirmed but credit did not start before lease expiry; auto-reversing");
                recovered++;
            } catch (RuntimeException ex) {
                log.error("Failed to recover expired DEBITED txnId={}: {}",
                        txn.getTxnId(), ex.getMessage(), ex);
            }
        }
        return recovered;
    }

    private int recoverExpiredCreditFailed(Instant now) {
        List<PaymentTransaction> expired = repository.findExpiredPending(
                DetailedState.CREDIT_FAILED,
                now,
                PageRequest.of(0, BATCH_SIZE));

        int recovered = 0;
        for (PaymentTransaction txn : expired) {
            try {
                String code = defaultIfBlank(txn.getResponseCode(), ResponseCode.CREDIT_DECLINED.getCode());
                String message = defaultIfBlank(txn.getResponseMessage(),
                        ResponseCode.CREDIT_DECLINED.getDefaultMessage());
                log.warn("CREDIT_FAILED txnId={} remained idle past lease; auto-reversing ({})",
                        txn.getTxnId(), code);
                handOffToReversal(txn, code, message);
                recovered++;
            } catch (RuntimeException ex) {
                log.error("Failed to recover expired CREDIT_FAILED txnId={}: {}",
                        txn.getTxnId(), ex.getMessage(), ex);
            }
        }
        return recovered;
    }

    private void promoteExpiredPending(
            DetailedState fromState,
            DetailedState toState,
            String message,
            Instant now) {
        List<PaymentTransaction> expired = repository.findExpiredPending(
                fromState,
                now,
                PageRequest.of(0, BATCH_SIZE));

        for (PaymentTransaction txn : expired) {
            try {
                txn.setDetailedState(toState);
                txn.setResponseCode(ResponseCode.DOWNSTREAM_TIMEOUT.getCode());
                txn.setResponseMessage(message);
                if (txn.getStatusCheckStartedAt() == null) {
                    txn.setStatusCheckStartedAt(now);
                }
                txn.setNextStatusCheckAt(now);
                transactionService.saveState(txn);
                log.warn("Promoted expired {} txnId={} to {} for reconciliation",
                        fromState, txn.getTxnId(), toState);
            } catch (RuntimeException ex) {
                log.error("Failed to promote expired {} txnId={}: {}",
                        fromState, txn.getTxnId(), ex.getMessage(), ex);
            }
        }
    }

    private void reconcileOne(PaymentTransaction txn, int maxAttempts) {
        boolean isDebit = txn.getDetailedState() == DetailedState.DEBIT_UNKNOWN;
        CbsTxnOperation operation = isDebit ? CbsTxnOperation.DEBIT : CbsTxnOperation.CREDIT;
        String targetIfsc = isDebit ? txn.getPayerIfsc() : txn.getPayeeIfsc();
        String bankCode = extractBankCode(targetIfsc);
        Optional<CbsEntry> cbsOpt = cbsRegistry.findActive(bankCode);

        int nextAttempt = txn.getStatusCheckAttempts() + 1;
        txn.setStatusCheckAttempts(nextAttempt);

        if (cbsOpt.isEmpty()) {
            log.warn("CBS {} unavailable for status check txnId={} op={} (attempt {}/{})",
                    bankCode, txn.getTxnId(), operation, nextAttempt, maxAttempts);
            scheduleNextCheck(txn, maxAttempts);
            txn.setResponseCode(ResponseCode.DOWNSTREAM_TIMEOUT.getCode());
            txn.setResponseMessage("CBS unavailable during status check; pending reconciliation");
            transactionService.saveState(txn);
            return;
        }

        CbsEntry targetCbs = cbsOpt.get();
        txn.setNextStatusCheckAt(computePreCallLease(targetCbs, nextAttempt));
        txn = transactionService.saveState(txn);

        DownstreamResult<CbsTxnStatusResponse> result = downstreamExecutor.checkTxnStatus(
                txn.getTxnId(),
                targetCbs,
                new CbsTxnStatusRequest(txn.getTxnId(), txn.getRrn(), operation));

        if (isDebit) {
            applyDebitStatusResult(txn, result, maxAttempts);
        } else {
            applyCreditStatusResult(txn, result, maxAttempts);
        }
    }

    private void applyDebitStatusResult(
            PaymentTransaction txn,
            DownstreamResult<CbsTxnStatusResponse> result,
            int maxAttempts) {
        switch (result) {
            case DownstreamResult.Ok<CbsTxnStatusResponse> ok -> {
                CbsTxnStatusResponse body = ok.body();
                switch (body.status()) {
                    case SUCCESS -> {
                        txn.setDebitCbsRefId(body.cbsRefId());
                        txn.setNextStatusCheckAt(computeTransitionLease());
                        txn.setDetailedState(DetailedState.DEBITED);
                        txn.setResponseCode(ResponseCode.DOWNSTREAM_TIMEOUT.getCode());
                        txn.setResponseMessage("Debit confirmed after timeout; initiating auto-reversal");
                        txn = transactionService.saveState(txn);
                        log.info("Status check confirmed DEBIT SUCCESS for txnId={}; auto-reversing",
                                txn.getTxnId());
                        handOffToReversal(
                                txn,
                                ResponseCode.DOWNSTREAM_TIMEOUT.getCode(),
                                "Debit confirmed after timeout; auto-reversing");
                        return;
                    }
                    case FAILED -> {
                        txn.setNextStatusCheckAt(null);
                        txn.setDetailedState(DetailedState.DEBIT_FAILED);
                        txn.setResponseCode(defaultIfBlank(body.responseCode(), ResponseCode.DEBIT_DECLINED.getCode()));
                        txn.setResponseMessage(defaultIfBlank(body.responseMessage(),
                                ResponseCode.DEBIT_DECLINED.getDefaultMessage()));
                        transactionService.saveState(txn);
                        log.info("Status check confirmed DEBIT FAILED for txnId={} ({})",
                                txn.getTxnId(), txn.getResponseCode());
                        return;
                    }
                    case NOT_FOUND -> {
                        if (isNotFoundConfirmed(txn)) {
                            txn.setNextStatusCheckAt(null);
                            txn.setDetailedState(DetailedState.DEBIT_FAILED);
                            txn.setResponseCode(ResponseCode.DEBIT_DECLINED.getCode());
                            txn.setResponseMessage("Debit not found on remitter CBS after grace window");
                            transactionService.saveState(txn);
                            log.info("Status check confirmed DEBIT NOT_FOUND after grace window for txnId={}",
                                    txn.getTxnId());
                            return;
                        }
                        log.info("Status check returned DEBIT NOT_FOUND inside grace window for txnId={} (attempt {}/{})",
                                txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
                    }
                    case PENDING -> log.info("Status check reports DEBIT PENDING for txnId={} (attempt {}/{})",
                            txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
                }
            }
            case DownstreamResult.ClientError<CbsTxnStatusResponse> _,
                 DownstreamResult.ConnectFailure<CbsTxnStatusResponse> _,
                 DownstreamResult.Ambiguous<CbsTxnStatusResponse> _ ->
                log.warn("Status check unresolved for DEBIT txnId={} (attempt {}/{})",
                        txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
        }

        txn.setDetailedState(DetailedState.DEBIT_UNKNOWN);
        txn.setResponseCode(ResponseCode.DOWNSTREAM_TIMEOUT.getCode());
        txn.setResponseMessage(ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());
        scheduleNextCheck(txn, maxAttempts);
        transactionService.saveState(txn);
    }

    private void applyCreditStatusResult(
            PaymentTransaction txn,
            DownstreamResult<CbsTxnStatusResponse> result,
            int maxAttempts) {
        switch (result) {
            case DownstreamResult.Ok<CbsTxnStatusResponse> ok -> {
                CbsTxnStatusResponse body = ok.body();
                switch (body.status()) {
                    case SUCCESS -> {
                        txn.setCreditCbsRefId(body.cbsRefId());
                        txn.setNextStatusCheckAt(null);
                        txn.setDetailedState(DetailedState.COMPLETED);
                        txn.setResponseCode(ResponseCode.SUCCESS.getCode());
                        txn.setResponseMessage(ResponseCode.SUCCESS.getDefaultMessage());
                        transactionService.saveState(txn);
                        log.info("Status check confirmed CREDIT SUCCESS for txnId={} -> COMPLETED",
                                txn.getTxnId());
                        return;
                    }
                    case FAILED -> {
                        String failCode = defaultIfBlank(body.responseCode(), ResponseCode.CREDIT_DECLINED.getCode());
                        String failMsg = defaultIfBlank(body.responseMessage(),
                                ResponseCode.CREDIT_DECLINED.getDefaultMessage());
                        txn.setNextStatusCheckAt(computeTransitionLease());
                        txn.setDetailedState(DetailedState.CREDIT_FAILED);
                        txn.setResponseCode(failCode);
                        txn.setResponseMessage(failMsg);
                        txn = transactionService.saveState(txn);
                        log.info("Status check confirmed CREDIT FAILED for txnId={} ({}); initiating reversal",
                                txn.getTxnId(), failCode);
                        handOffToReversal(txn, failCode, failMsg);
                        return;
                    }
                    case NOT_FOUND -> {
                        if (isNotFoundConfirmed(txn)) {
                            String failCode = ResponseCode.CREDIT_DECLINED.getCode();
                            String failMsg = "Credit not found on payee CBS after grace window";
                            txn.setNextStatusCheckAt(computeTransitionLease());
                            txn.setDetailedState(DetailedState.CREDIT_FAILED);
                            txn.setResponseCode(failCode);
                            txn.setResponseMessage(failMsg);
                            txn = transactionService.saveState(txn);
                            log.info("Status check confirmed CREDIT NOT_FOUND after grace window for txnId={}; initiating reversal",
                                    txn.getTxnId());
                            handOffToReversal(txn, failCode, failMsg);
                            return;
                        }
                        log.info("Status check returned CREDIT NOT_FOUND inside grace window for txnId={} (attempt {}/{})",
                                txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
                    }
                    case PENDING -> log.info("Status check reports CREDIT PENDING for txnId={} (attempt {}/{})",
                            txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
                }
            }
            case DownstreamResult.ClientError<CbsTxnStatusResponse> _,
                 DownstreamResult.ConnectFailure<CbsTxnStatusResponse> _,
                 DownstreamResult.Ambiguous<CbsTxnStatusResponse> _ ->
                log.warn("Status check unresolved for CREDIT txnId={} (attempt {}/{})",
                        txn.getTxnId(), txn.getStatusCheckAttempts(), maxAttempts);
        }

        txn.setDetailedState(DetailedState.CREDIT_UNKNOWN);
        txn.setResponseCode(ResponseCode.DOWNSTREAM_TIMEOUT.getCode());
        txn.setResponseMessage(ResponseCode.DOWNSTREAM_TIMEOUT.getDefaultMessage());
        scheduleNextCheck(txn, maxAttempts);
        transactionService.saveState(txn);
    }

    private void handOffToReversal(PaymentTransaction txn, String code, String message) {
        String reason = truncate(code + ": " + message, PaymentTransaction.MAX_REVERSAL_REASON_LENGTH);
        txn.setNextStatusCheckAt(null);
        txn.setReversalStatus(ReversalStatus.PENDING);
        txn.setReversalStatusCheckStartedAt(null);
        txn.setReversalReason(reason);
        txn.setReversalAttempts(0);
        txn.setNextReversalRetryAt(Instant.now());
        txn.setDetailedState(DetailedState.REVERSAL_PENDING);
        txn.setResponseCode(code);
        txn.setResponseMessage(message);
        txn = transactionService.saveState(txn);
        reversalRetryService.retryTransaction(txn);
    }

    private boolean isNotFoundConfirmed(PaymentTransaction txn) {
        if (txn.getStatusCheckAttempts() < properties.effectiveNotFoundMinAttempts()) {
            return false;
        }
        Instant baseline = txn.getStatusCheckStartedAt() != null
                ? txn.getStatusCheckStartedAt()
                : txn.getCreatedAt();
        if (baseline == null) {
            return false;
        }
        return Duration.between(baseline, Instant.now()).toMillis() >= properties.effectiveNotFoundGraceMs();
    }

    private Instant computeTransitionLease() {
        return Instant.now().plusMillis(Math.max(0L, properties.effectivePreCallLeaseBufferMs()));
    }

    private Instant computePreCallLease(CbsEntry entry, int attempt) {
        long bufferMs = Math.max(0L, entry.connectTimeoutMs()) + Math.max(0L, entry.readTimeoutMs());
        long delayMs = properties.backoffDelayMs(attempt) + bufferMs;
        return Instant.now().plusMillis(delayMs);
    }

    private void scheduleNextCheck(PaymentTransaction txn, int maxAttempts) {
        long delayMs = properties.backoffDelayMs(txn.getStatusCheckAttempts());
        txn.setNextStatusCheckAt(Instant.now().plusMillis(delayMs));
        if (txn.getStatusCheckAttempts() >= maxAttempts) {
            log.error("Max status-check attempts ({}) reached for txnId={} state={}; continuing capped-backoff polling (manual reconciliation recommended)",
                    maxAttempts, txn.getTxnId(), txn.getDetailedState());
        }
    }
}
