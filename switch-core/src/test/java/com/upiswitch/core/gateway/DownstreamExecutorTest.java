package com.upiswitch.core.gateway;

import com.sun.net.httpserver.HttpServer;
import com.upiswitch.contracts.dto.cbs.CbsDebitRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.dto.psp.VpaResolveRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.contracts.enums.VpaStatus;
import com.upiswitch.core.config.SwitchRoutingProperties;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.repository.PaymentHopLogRepository;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.YamlCbsRegistry;
import com.upiswitch.core.registry.http.HttpClientFactory;
import com.upiswitch.core.registry.psp.PspEntry;
import com.upiswitch.core.registry.psp.YamlPspRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DownstreamExecutorTest {

    private HttpServer server;
    private int port;
    private final AtomicInteger statusCode = new AtomicInteger(200);
    private final AtomicReference<String> responseBody = new AtomicReference<>("");
    private final AtomicLong delayMs = new AtomicLong(0);

    private PaymentHopLogRepository hopLogRepository;
    private DownstreamExecutor executor;
    private PspEntry pspEntry;
    private CbsEntry cbsEntry;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            long sleep = delayMs.get();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (bytes.length == 0) {
                exchange.sendResponseHeaders(statusCode.get(), -1);
            } else {
                exchange.sendResponseHeaders(statusCode.get(), bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
            exchange.close();
        });
        server.start();

        String baseUrl = "http://127.0.0.1:" + port;
        SwitchRoutingProperties props = new SwitchRoutingProperties(
                Map.of("beta", new SwitchRoutingProperties.ParticipantConfig(
                        baseUrl, ParticipantStatus.ACTIVE, 500, 300)),
                Map.of("HDFC", new SwitchRoutingProperties.ParticipantConfig(
                        baseUrl, ParticipantStatus.ACTIVE, 500, 300))
        );
        HttpClientFactory factory = new HttpClientFactory();
        YamlPspRegistry pspRegistry = new YamlPspRegistry(props, factory);
        YamlCbsRegistry cbsRegistry = new YamlCbsRegistry(props, factory);
        hopLogRepository = mock(PaymentHopLogRepository.class);
        when(hopLogRepository.save(any(PaymentHopLog.class))).thenAnswer(inv -> inv.getArgument(0));

        executor = new DownstreamExecutor(pspRegistry, cbsRegistry, hopLogRepository);
        pspEntry = pspRegistry.findActive("beta").orElseThrow();
        cbsEntry = cbsRegistry.findActive("HDFC").orElseThrow();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private CbsDebitRequest sampleDebitRequest() {
        return new CbsDebitRequest(
                "TXN-1", "636210000001", "1000000001", "HDFC0001234",
                1000L, "INR", "bob@beta", "note", Instant.parse("2026-12-28T10:00:00Z")
        );
    }

    private PaymentHopLog captureSavedHopLog() {
        ArgumentCaptor<PaymentHopLog> captor = ArgumentCaptor.forClass(PaymentHopLog.class);
        verify(hopLogRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void returnsOkAndLogsSuccessForValid200() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"2000000001","ifsc":"ICIC0005678","holderName":"Bob Verma",
                 "responseCode":"00","responseMessage":"OK"}
                """);

        DownstreamResult<VpaResolveResponse> result =
                executor.resolveVpa("TXN-1", pspEntry, new VpaResolveRequest("TXN-1", "bob@beta"));

        assertThat(result).isInstanceOf(DownstreamResult.Ok.class);
        DownstreamResult.Ok<VpaResolveResponse> ok = (DownstreamResult.Ok<VpaResolveResponse>) result;
        assertThat(ok.httpStatus()).isEqualTo(200);
        assertThat(ok.body().status()).isEqualTo(VpaStatus.ACTIVE);
        assertThat(ok.body().ifsc()).isEqualTo("ICIC0005678");

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHop()).isEqualTo(HopType.VPA_RESOLVE);
        assertThat(log.getTargetParticipant()).isEqualTo("beta");
        assertThat(log.getTargetUrl()).isEqualTo("http://127.0.0.1:" + port + "/v1/psp/vpa/resolve");
        assertThat(log.getHttpStatus()).isEqualTo(200);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.SUCCESS);
        assertThat(log.getResponseCode()).isEqualTo("00");
    }

    @Test
    void returnsOkAndLogsFailedFor200BusinessDecline() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U51","responseMessage":"Insufficient funds",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """);

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ok.class);
        assertThat(((DownstreamResult.Ok<CbsTxnResponse>) result).body().status())
                .isEqualTo(CbsTxnStatus.FAILED);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHop()).isEqualTo(HopType.CBS_DEBIT);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.FAILED);
        assertThat(log.getResponseCode()).isEqualTo("U51");
    }

    @Test
    void classifiesEmpty200BodyAsAmbiguous() {
        statusCode.set(200);
        responseBody.set("");

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        assertThat(((DownstreamResult.Ambiguous<CbsTxnResponse>) result).httpStatus()).isEqualTo(200);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isEqualTo(200);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
    }

    @Test
    void classifies404And400AsClientError() {
        statusCode.set(404);
        responseBody.set("{\"error\":\"not found\"}");

        DownstreamResult<VpaResolveResponse> res404 =
                executor.resolveVpa("TXN-1", pspEntry, new VpaResolveRequest("TXN-1", "x@beta"));

        assertThat(res404).isInstanceOf(DownstreamResult.ClientError.class);
        assertThat(((DownstreamResult.ClientError<VpaResolveResponse>) res404).httpStatus()).isEqualTo(404);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isEqualTo(404);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.FAILED);
    }

    @Test
    void classifies400OnDebitAsClientError() {
        statusCode.set(400);
        responseBody.set("{\"error\":\"bad request\"}");

        DownstreamResult<CbsTxnResponse> res400 =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(res400).isInstanceOf(DownstreamResult.ClientError.class);
        assertThat(((DownstreamResult.ClientError<CbsTxnResponse>) res400).httpStatus()).isEqualTo(400);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isEqualTo(400);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.FAILED);
    }

    @Test
    void classifies500AsAmbiguous() {
        statusCode.set(500);
        responseBody.set("{\"error\":\"boom\"}");

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        assertThat(((DownstreamResult.Ambiguous<CbsTxnResponse>) result).httpStatus()).isEqualTo(500);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isEqualTo(500);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
    }

    @Test
    void classifiesReadTimeoutAsAmbiguousWithTimeoutOutcome() {
        statusCode.set(200);
        responseBody.set("{\"txnId\":\"TXN-1\"}");
        delayMs.set(700);

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        assertThat(((DownstreamResult.Ambiguous<CbsTxnResponse>) result).httpStatus()).isNull();

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isNull();
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.TIMEOUT);
    }

    @Test
    void classifiesConnectionRefusedAsConnectFailure() throws IOException {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        String deadUrl = "http://127.0.0.1:" + unusedPort;
        CbsEntry deadCbs = new CbsEntry("DEAD", deadUrl, ParticipantStatus.ACTIVE, 500, 300);

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", deadCbs, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.ConnectFailure.class);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHttpStatus()).isNull();
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
        assertThat(log.getTargetParticipant()).isEqualTo("DEAD");
    }

    @Test
    void classifies200WithNullStatusAsAmbiguous() {
        statusCode.set(200);
        responseBody.set("{}");

        DownstreamResult<CbsTxnResponse> result =
                executor.credit("TXN-1", cbsEntry, new com.upiswitch.contracts.dto.cbs.CbsCreditRequest(
                        "TXN-1", "636210000001", "2000000001", "ICIC0005678",
                        1000L, "INR", "alice@alpha", "note", Instant.parse("2026-12-28T10:00:00Z")));

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        assertThat(((DownstreamResult.Ambiguous<CbsTxnResponse>) result).httpStatus()).isEqualTo(200);

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHop()).isEqualTo(HopType.CBS_CREDIT);
        assertThat(log.getHttpStatus()).isEqualTo(200);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
    }

    @Test
    void classifies200SuccessWithBlankCbsRefIdAsAmbiguous() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","cbsRefId":"   ","status":"SUCCESS",
                 "responseCode":"00","responseMessage":"OK",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """);

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        assertThat(((DownstreamResult.Ambiguous<CbsTxnResponse>) result).detail())
                .contains("cbsRefId");

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
    }

    @Test
    void returnsCbsOutcomeEvenWhenHopLogPersistenceFails() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","cbsRefId":"DR-42","status":"SUCCESS",
                 "responseCode":"00","responseMessage":"Debited",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """);
        when(hopLogRepository.save(any(PaymentHopLog.class)))
                .thenThrow(new RuntimeException("audit db down"));

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ok.class);
        assertThat(((DownstreamResult.Ok<CbsTxnResponse>) result).body().cbsRefId()).isEqualTo("DR-42");
    }

    @Test
    void truncatesOversizedHopLogResponseCode() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","cbsRefId":null,"status":"FAILED",
                 "responseCode":"OVERLONG_CODE_12345","responseMessage":"Declined",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """);

        DownstreamResult<CbsTxnResponse> result =
                executor.debit("TXN-1", cbsEntry, sampleDebitRequest());

        assertThat(result).isInstanceOf(DownstreamResult.Ok.class);
        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getResponseCode()).isEqualTo("OVERLONG");
    }

    @Test
    void checksCbsTxnStatusAndLogsCbsStatusCheckHop() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","operation":"CREDIT","status":"SUCCESS","cbsRefId":"CR-77",
                 "responseCode":"00","responseMessage":"OK",
                 "processedAt":"2026-12-29T10:00:01Z"}
                """);

        DownstreamResult<CbsTxnStatusResponse> result = executor.checkTxnStatus(
                "TXN-1", cbsEntry, new CbsTxnStatusRequest("TXN-1", "636210000001", CbsTxnOperation.CREDIT));

        assertThat(result).isInstanceOf(DownstreamResult.Ok.class);
        assertThat(((DownstreamResult.Ok<CbsTxnStatusResponse>) result).body().status())
                .isEqualTo(CbsTxnQueryStatus.SUCCESS);
        assertThat(((DownstreamResult.Ok<CbsTxnStatusResponse>) result).body().cbsRefId())
                .isEqualTo("CR-77");

        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHop()).isEqualTo(HopType.CBS_STATUS_CHECK);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.SUCCESS);
        assertThat(log.getResponseCode()).isEqualTo("00");
    }

    @Test
    void classifiesStatusCheckSuccessWithBlankCbsRefIdAsAmbiguous() {
        statusCode.set(200);
        responseBody.set("""
                {"txnId":"TXN-1","operation":"CREDIT","status":"SUCCESS","cbsRefId":"",
                 "responseCode":"00","responseMessage":"OK",
                 "processedAt":"2026-12-29T10:00:01Z"}
                """);

        DownstreamResult<CbsTxnStatusResponse> result = executor.checkTxnStatus(
                "TXN-1", cbsEntry, new CbsTxnStatusRequest("TXN-1", "636210000001", CbsTxnOperation.CREDIT));

        assertThat(result).isInstanceOf(DownstreamResult.Ambiguous.class);
        PaymentHopLog log = captureSavedHopLog();
        assertThat(log.getHop()).isEqualTo(HopType.CBS_STATUS_CHECK);
        assertThat(log.getOutcome()).isEqualTo(HopOutcome.ERROR);
    }
}
