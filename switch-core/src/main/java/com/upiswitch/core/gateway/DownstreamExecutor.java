package com.upiswitch.core.gateway;

import com.upiswitch.contracts.dto.cbs.CbsCreditRequest;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsReversalRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.dto.psp.VpaResolveRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.VpaStatus;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.repository.PaymentHopLogRepository;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import com.upiswitch.core.registry.psp.PspEntry;
import com.upiswitch.core.registry.psp.PspRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.upiswitch.core.payment.support.PaymentIdentifiers.isBlank;
import static com.upiswitch.core.payment.support.PaymentIdentifiers.truncate;

@Component
@RequiredArgsConstructor
@Slf4j
public class DownstreamExecutor {

    private static final String PSP_RESOLVE_PATH = "/v1/psp/vpa/resolve";
    private static final String CBS_DEBIT_PATH = "/v1/cbs/debit";
    private static final String CBS_CREDIT_PATH = "/v1/cbs/credit";
    private static final String CBS_REVERSAL_PATH = "/v1/cbs/reversal";
    private static final String CBS_STATUS_PATH = "/v1/cbs/status";

    private final PspRegistry pspRegistry;
    private final CbsRegistry cbsRegistry;
    private final PaymentHopLogRepository hopLogRepository;

    public DownstreamResult<VpaResolveResponse> resolveVpa(
            String txnId,
            PspEntry entry,
            VpaResolveRequest request) {
        return executePsp(
                txnId,
                HopType.VPA_RESOLVE,
                entry,
                PSP_RESOLVE_PATH,
                () -> pspRegistry.clientFor(entry).resolveVpa(request),
                resp -> resp.status() == VpaStatus.ACTIVE ? HopOutcome.SUCCESS : HopOutcome.FAILED,
                resp -> resp.responseCode());
    }

    public DownstreamResult<CbsTxnResponse> debit(
            String txnId,
            CbsEntry entry,
            CbsDebitRequest request) {
        return executeCbs(
                txnId,
                HopType.CBS_DEBIT,
                entry,
                CBS_DEBIT_PATH,
                () -> cbsRegistry.clientFor(entry).debit(request));
    }

    public DownstreamResult<CbsTxnResponse> credit(
            String txnId,
            CbsEntry entry,
            CbsCreditRequest request) {
        return executeCbs(
                txnId,
                HopType.CBS_CREDIT,
                entry,
                CBS_CREDIT_PATH,
                () -> cbsRegistry.clientFor(entry).credit(request));
    }

    public DownstreamResult<CbsTxnResponse> reverse(
            String txnId,
            CbsEntry entry,
            CbsReversalRequest request) {
        return executeCbs(
                txnId,
                HopType.CBS_REVERSAL,
                entry,
                CBS_REVERSAL_PATH,
                () -> cbsRegistry.clientFor(entry).reverse(request));
    }

    public DownstreamResult<CbsTxnStatusResponse> checkTxnStatus(
            String txnId,
            CbsEntry entry,
            CbsTxnStatusRequest request) {
        return executeCbsStatus(
                txnId,
                HopType.CBS_STATUS_CHECK,
                entry,
                CBS_STATUS_PATH,
                () -> cbsRegistry.clientFor(entry).checkStatus(request));
    }

    private <T> DownstreamResult<T> executePsp(
            String txnId,
            HopType hop,
            PspEntry entry,
            String path,
            Supplier<T> call,
            Function<T, HopOutcome> outcomeExtractor,
            Function<T, String> responseCodeExtractor) {
        return execute(
                txnId,
                hop,
                entry.handle(),
                joinUrl(entry.baseUrl(), path),
                call,
                ignored -> null,
                outcomeExtractor,
                responseCodeExtractor);
    }

    private DownstreamResult<CbsTxnResponse> executeCbs(
            String txnId,
            HopType hop,
            CbsEntry entry,
            String path,
            Supplier<CbsTxnResponse> call) {
        return execute(
                txnId,
                hop,
                entry.bankCode(),
                joinUrl(entry.baseUrl(), path),
                call,
                DownstreamExecutor::validateCbsBody,
                resp -> resp.status() == CbsTxnStatus.SUCCESS ? HopOutcome.SUCCESS : HopOutcome.FAILED,
                resp -> resp.responseCode());
    }

    private DownstreamResult<CbsTxnStatusResponse> executeCbsStatus(
            String txnId,
            HopType hop,
            CbsEntry entry,
            String path,
            Supplier<CbsTxnStatusResponse> call) {
        return execute(
                txnId,
                hop,
                entry.bankCode(),
                joinUrl(entry.baseUrl(), path),
                call,
                DownstreamExecutor::validateCbsStatusBody,
                resp -> switch (resp.status()) {
                    case SUCCESS, PENDING -> HopOutcome.SUCCESS;
                    case FAILED, NOT_FOUND -> HopOutcome.FAILED;
                },
                resp -> resp.responseCode());
    }

    private static String validateCbsBody(CbsTxnResponse resp) {
        if (resp.status() == null) {
            return "Missing CBS status in response";
        }
        if (resp.status() == CbsTxnStatus.SUCCESS && isBlank(resp.cbsRefId())) {
            return "Missing cbsRefId on SUCCESS response";
        }
        return null;
    }

    private static String validateCbsStatusBody(CbsTxnStatusResponse resp) {
        if (resp.status() == null) {
            return "Missing CBS query status in response";
        }
        if (resp.status() == CbsTxnQueryStatus.SUCCESS && isBlank(resp.cbsRefId())) {
            return "Missing cbsRefId on SUCCESS status response";
        }
        return null;
    }

    private <T> DownstreamResult<T> execute(
            String txnId,
            HopType hop,
            String targetParticipant,
            String targetUrl,
            Supplier<T> call,
            Function<T, String> malformedBodyReasonExtractor,
            Function<T, HopOutcome> outcomeExtractor,
            Function<T, String> responseCodeExtractor) {
        long startNanos = System.nanoTime();
        Integer httpStatus = null;
        HopOutcome outcome = HopOutcome.ERROR;
        String responseCode = null;
        DownstreamResult<T> result;

        try {
            T body = call.get();
            long latencyMs = elapsedMillis(startNanos);
            if (body == null) {
                httpStatus = 200;
                outcome = HopOutcome.ERROR;
                log.warn("Empty 200 response from {} ({}) for txnId={}", targetParticipant, hop, txnId);
                result = new DownstreamResult.Ambiguous<>(200, "Empty response body", latencyMs);
            } else {
                httpStatus = 200;
                responseCode = responseCodeExtractor.apply(body);
                String malformedReason = malformedBodyReasonExtractor.apply(body);
                if (malformedReason != null) {
                    outcome = HopOutcome.ERROR;
                    log.warn("Malformed 200 response from {} ({}) for txnId={}: {}",
                            targetParticipant, hop, txnId, malformedReason);
                    result = new DownstreamResult.Ambiguous<>(200, malformedReason, latencyMs);
                } else {
                    outcome = outcomeExtractor.apply(body);
                    result = new DownstreamResult.Ok<>(body, 200, latencyMs);
                }
            }
        } catch (RestClientResponseException ex) {
            long latencyMs = elapsedMillis(startNanos);
            httpStatus = ex.getStatusCode().value();
            if (ex.getStatusCode().is4xxClientError()) {
                outcome = HopOutcome.FAILED;
                result = new DownstreamResult.ClientError<>(httpStatus, ex.getStatusText(), latencyMs);
            } else {
                outcome = HopOutcome.ERROR;
                result = new DownstreamResult.Ambiguous<>(httpStatus, ex.getStatusText(), latencyMs);
            }
            log.warn("HTTP {} from {} ({}) for txnId={}: {}", httpStatus, targetParticipant, hop, txnId,
                    ex.getStatusText());
        } catch (ResourceAccessException ex) {
            long latencyMs = elapsedMillis(startNanos);
            if (isConnectFailure(ex)) {
                outcome = HopOutcome.ERROR;
                result = new DownstreamResult.ConnectFailure<>(rootMessage(ex), latencyMs);
                log.warn("Connect failure to {} ({}) for txnId={}: {}", targetParticipant, hop, txnId, rootMessage(ex));
            } else if (isReadTimeout(ex)) {
                outcome = HopOutcome.TIMEOUT;
                result = new DownstreamResult.Ambiguous<>(null, rootMessage(ex), latencyMs);
                log.warn("Read timeout from {} ({}) for txnId={}: {}", targetParticipant, hop, txnId, rootMessage(ex));
            } else {
                outcome = HopOutcome.ERROR;
                result = new DownstreamResult.Ambiguous<>(null, rootMessage(ex), latencyMs);
                log.warn("I/O error from {} ({}) for txnId={}: {}", targetParticipant, hop, txnId, rootMessage(ex));
            }
        } catch (RuntimeException ex) {
            long latencyMs = elapsedMillis(startNanos);
            outcome = HopOutcome.ERROR;
            result = new DownstreamResult.Ambiguous<>(null, rootMessage(ex), latencyMs);
            log.warn("Unexpected error calling {} ({}) for txnId={}: {}", targetParticipant, hop, txnId,
                    rootMessage(ex));
        } finally {
            long latencyMs = elapsedMillis(startNanos);
            try {
                hopLogRepository.save(new PaymentHopLog(
                        txnId,
                        hop,
                        truncate(targetParticipant, PaymentHopLog.MAX_TARGET_PARTICIPANT_LENGTH),
                        truncate(targetUrl, PaymentHopLog.MAX_TARGET_URL_LENGTH),
                        httpStatus,
                        outcome,
                        truncate(responseCode, PaymentHopLog.MAX_RESPONSE_CODE_LENGTH),
                        latencyMs,
                        Instant.now()));
            } catch (RuntimeException ex) {
                log.error("Failed to persist hop log for txnId={} hop={}: {}",
                        txnId, hop, ex.getMessage(), ex);
            }
        }

        return result;
    }

    private static boolean isConnectFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            // Check HttpConnectTimeoutException before HttpTimeoutException (its
            // superclass)
            if (current instanceof HttpConnectTimeoutException
                    || current instanceof ConnectException
                    || current instanceof UnknownHostException
                    || current instanceof UnresolvedAddressException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isReadTimeout(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static String joinUrl(String baseUrl, String path) {
        String normalizedBase = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : baseUrl;
        return normalizedBase + path;
    }

    private static String rootMessage(Throwable ex) {
        Throwable current = ex;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() != null ? current.getMessage() : current.getClass().getSimpleName();
    }
}
