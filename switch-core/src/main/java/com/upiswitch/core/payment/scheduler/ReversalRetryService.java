package com.upiswitch.core.payment.scheduler;

import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.ResponseCode;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.config.ReversalRetryProperties;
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
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.upiswitch.core.payment.support.PaymentIdentifiers.defaultIfBlank;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.extractBankCode;

@Service
@RequiredArgsConstructor
@Slf4j
public class ReversalRetryService {

    private static final Set<DetailedState> RETRYABLE_STATES = Set.of(
            DetailedState.REVERSAL_PENDING,
            DetailedState.REVERSAL_UNKNOWN,
            DetailedState.REVERSAL_FAILED);

    private final PaymentTransactionRepository repository;
    private final PaymentTransactionService transactionService;
    private final CbsRegistry cbsRegistry;
    private final DownstreamExecutor downstreamExecutor;
    private final ReversalRetryProperties properties;
    private final StatusCheckProperties statusCheckProperties;

    public int retryDueReversals() {
        int maxAttempts = properties.effectiveMaxAttempts();
        List<PaymentTransaction> due = repository
                .findTop50ByDetailedStateInAndNextReversalRetryAtLessThanEqualOrderByNextReversalRetryAtAsc(
                        RETRYABLE_STATES,
                        Instant.now());

        int processed = 0;
        for (PaymentTransaction txn : due) {
            try {
                retryOne(txn, maxAttempts);
                processed++;
            } catch (RuntimeException ex) {
                log.error("Unexpected error retrying reversal for txnId={}: {}",
                        txn.getTxnId(), ex.getMessage(), ex);
            }
        }
        return processed;
    }

    public PaymentTransaction retryTransaction(PaymentTransaction txn) {
        return retryOne(txn, properties.effectiveMaxAttempts());
    }

    private PaymentTransaction retryOne(PaymentTransaction txn, int maxAttempts) {
        String bankCode = extractBankCode(txn.getPayerIfsc());
        Optional<CbsEntry> payerCbsOpt = cbsRegistry.findActive(bankCode);

        boolean checkPreviousAttempt = txn.getDetailedState() == DetailedState.REVERSAL_UNKNOWN
                || (txn.getDetailedState() == DetailedState.REVERSAL_PENDING && txn.getReversalAttempts() > 0);
        int nextAttempt = txn.getReversalAttempts() + 1;
        txn.setReversalAttempts(nextAttempt);

        if (payerCbsOpt.isEmpty()) {
            log.warn("Payer CBS {} unavailable for reversal retry txnId={} (attempt {}/{})",
                    bankCode, txn.getTxnId(), nextAttempt, maxAttempts);
            scheduleNextRetry(txn, maxAttempts);
            if (checkPreviousAttempt) {
                if (txn.getReversalStatusCheckStartedAt() == null) {
                    txn.setReversalStatusCheckStartedAt(Instant.now());
                }
                txn.setReversalStatus(ReversalStatus.PENDING);
                txn.setDetailedState(DetailedState.REVERSAL_UNKNOWN);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage("Payer CBS unavailable during reversal status check");
            } else {
                txn.setReversalStatus(ReversalStatus.FAILED);
                txn.setDetailedState(DetailedState.REVERSAL_FAILED);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage("Payer CBS unavailable during reversal retry");
            }
            return transactionService.saveState(txn);
        }

        CbsEntry payerCbs = payerCbsOpt.get();
        txn.setNextReversalRetryAt(computePreCallLease(payerCbs, nextAttempt));
        String reason = defaultIfBlank(txn.getReversalReason(), ResponseCode.CREDIT_DECLINED.getDefaultMessage());
        if (checkPreviousAttempt) {
            if (txn.getReversalStatusCheckStartedAt() == null) {
                txn.setReversalStatusCheckStartedAt(Instant.now());
            }
            txn.setReversalStatus(ReversalStatus.PENDING);
            txn.setDetailedState(DetailedState.REVERSAL_UNKNOWN);
            txn = transactionService.saveState(txn);

            DownstreamResult<CbsTxnStatusResponse> statusResult = downstreamExecutor.checkTxnStatus(
                    txn.getTxnId(),
                    payerCbs,
                    new CbsTxnStatusRequest(txn.getTxnId(), txn.getRrn(), CbsTxnOperation.REVERSAL));

            Optional<PaymentTransaction> resolved = applyReversalStatusResult(txn, statusResult, reason, maxAttempts);
            if (resolved.isPresent()) {
                return resolved.get();
            }
            txn.setReversalStatusCheckStartedAt(null);
            txn.setNextReversalRetryAt(computePreCallLease(payerCbs, nextAttempt));
        }

        txn.setReversalStatus(ReversalStatus.PENDING);
        txn.setDetailedState(DetailedState.REVERSAL_PENDING);
        txn = transactionService.saveState(txn);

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

        return applyResult(txn, result, reason, maxAttempts);
    }

    private Optional<PaymentTransaction> applyReversalStatusResult(
            PaymentTransaction txn,
            DownstreamResult<CbsTxnStatusResponse> statusResult,
            String reason,
            int maxAttempts) {
        if (statusResult instanceof DownstreamResult.Ok<CbsTxnStatusResponse> ok) {
            CbsTxnStatusResponse body = ok.body();
            switch (body.status()) {
                case SUCCESS -> {
                    txn.setReversalCbsRefId(body.cbsRefId());
                    txn.setReversalStatus(ReversalStatus.SUCCESS);
                    txn.setReversalStatusCheckStartedAt(null);
                    txn.setDetailedState(DetailedState.REVERSED);
                    txn.setNextReversalRetryAt(null);
                    txn.setResponseCode(extractOriginalCode(reason));
                    txn.setResponseMessage("Credit failed; debit reversed (confirmed via status check)");
                    PaymentTransaction saved = transactionService.saveState(txn);
                    log.info("Status check confirmed REVERSAL SUCCESS for txnId={} on attempt {}",
                            saved.getTxnId(), saved.getReversalAttempts());
                    return Optional.of(saved);
                }
                case FAILED -> {
                    log.info("Status check confirmed REVERSAL FAILED for txnId={}; retrying reversal",
                            txn.getTxnId());
                    return Optional.empty();
                }
                case NOT_FOUND -> {
                    if (isNotFoundConfirmed(txn)) {
                        log.info("Status check confirmed REVERSAL NOT_FOUND after grace window for txnId={}; retrying reversal",
                                txn.getTxnId());
                        return Optional.empty();
                    }
                    log.info("Status check returned REVERSAL NOT_FOUND inside grace window for txnId={} (attempt {}/{})",
                            txn.getTxnId(), txn.getReversalAttempts(), maxAttempts);
                }
                case PENDING -> log.info("Status check reports REVERSAL PENDING for txnId={} (attempt {}/{})",
                        txn.getTxnId(), txn.getReversalAttempts(), maxAttempts);
            }
        } else {
            log.warn("Status check unresolved for REVERSAL txnId={} (attempt {}/{})",
                    txn.getTxnId(), txn.getReversalAttempts(), maxAttempts);
        }

        txn.setReversalStatus(ReversalStatus.PENDING);
        txn.setDetailedState(DetailedState.REVERSAL_UNKNOWN);
        txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
        txn.setResponseMessage("Reversal status unresolved; pending reconciliation");
        scheduleNextRetry(txn, maxAttempts);
        return Optional.of(transactionService.saveState(txn));
    }

    private boolean isNotFoundConfirmed(PaymentTransaction txn) {
        if (txn.getReversalAttempts() < statusCheckProperties.effectiveNotFoundMinAttempts()) {
            return false;
        }
        Instant baseline = txn.getReversalStatusCheckStartedAt();
        if (baseline == null) {
            return false;
        }
        return Duration.between(baseline, Instant.now()).toMillis() >= statusCheckProperties.effectiveNotFoundGraceMs();
    }

    private PaymentTransaction applyResult(
            PaymentTransaction txn,
            DownstreamResult<CbsTxnResponse> result,
            String reason,
            int maxAttempts) {
        switch (result) {
            case DownstreamResult.Ok<CbsTxnResponse> ok -> {
                CbsTxnResponse body = ok.body();
                if (body.status() == CbsTxnStatus.SUCCESS) {
                    txn.setReversalCbsRefId(body.cbsRefId());
                    txn.setReversalStatus(ReversalStatus.SUCCESS);
                    txn.setReversalStatusCheckStartedAt(null);
                    txn.setDetailedState(DetailedState.REVERSED);
                    txn.setNextReversalRetryAt(null);
                    txn.setResponseCode(extractOriginalCode(reason));
                    txn.setResponseMessage("Credit failed; debit reversed on retry");
                    PaymentTransaction saved = transactionService.saveState(txn);
                    log.info("Reversal retry succeeded for txnId={} on attempt {}",
                            saved.getTxnId(), saved.getReversalAttempts());
                    return saved;
                }
                txn.setReversalStatus(ReversalStatus.FAILED);
                txn.setReversalStatusCheckStartedAt(null);
                txn.setDetailedState(DetailedState.REVERSAL_FAILED);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage(defaultIfBlank(body.responseMessage(),
                        ResponseCode.REVERSAL_FAILED.getDefaultMessage()));
            }
            case DownstreamResult.ClientError<CbsTxnResponse> _ -> {
                txn.setReversalStatus(ReversalStatus.FAILED);
                txn.setReversalStatusCheckStartedAt(null);
                txn.setDetailedState(DetailedState.REVERSAL_FAILED);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage(ResponseCode.REVERSAL_FAILED.getDefaultMessage());
            }
            case DownstreamResult.ConnectFailure<CbsTxnResponse> _ -> {
                txn.setReversalStatus(ReversalStatus.FAILED);
                txn.setReversalStatusCheckStartedAt(null);
                txn.setDetailedState(DetailedState.REVERSAL_FAILED);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage(ResponseCode.REVERSAL_FAILED.getDefaultMessage());
            }
            case DownstreamResult.Ambiguous<CbsTxnResponse> _ -> {
                txn.setReversalStatus(ReversalStatus.PENDING);
                if (txn.getReversalStatusCheckStartedAt() == null) {
                    txn.setReversalStatusCheckStartedAt(Instant.now());
                }
                txn.setDetailedState(DetailedState.REVERSAL_UNKNOWN);
                txn.setResponseCode(ResponseCode.REVERSAL_FAILED.getCode());
                txn.setResponseMessage("Reversal retry ambiguous; pending reconciliation");
            }
        }
        scheduleNextRetry(txn, maxAttempts);
        return transactionService.saveState(txn);
    }

    private Instant computePreCallLease(CbsEntry payerCbs, int attempt) {
        long bufferMs = Math.max(0L, payerCbs.connectTimeoutMs()) + Math.max(0L, payerCbs.readTimeoutMs());
        long delayMs = properties.backoffDelayMs(attempt) + bufferMs;
        return Instant.now().plusMillis(delayMs);
    }

    private void scheduleNextRetry(PaymentTransaction txn, int maxAttempts) {
        long delayMs = properties.backoffDelayMs(txn.getReversalAttempts());
        txn.setNextReversalRetryAt(Instant.now().plusMillis(delayMs));
        if (txn.getReversalAttempts() >= maxAttempts) {
            log.error("Max reversal retry attempts ({}) reached for txnId={} state={}; continuing capped-backoff retries (manual reconciliation recommended)",
                    maxAttempts, txn.getTxnId(), txn.getDetailedState());
        }
    }

    private static String extractOriginalCode(String reason) {
        int colon = reason.indexOf(':');
        if (colon > 0 && colon <= 8) {
            return reason.substring(0, colon).trim();
        }
        return ResponseCode.CREDIT_DECLINED.getCode();
    }
}
