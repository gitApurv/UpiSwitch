package com.upiswitch.core.payment.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.upiswitch.contracts.dto.payment.PayerDetails;
import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.payment.PaymentResponse;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.payment.exception.IdempotencyConflictException;
import com.upiswitch.core.payment.exception.InvalidPaymentRequestException;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.repository.PaymentHopLogRepository;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:switchorchtest;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "switch.reversal-retry.enabled=false",
        "switch.status-check.enabled=false"
})
class PaymentOrchestratorIntegrationTest {

    private static final int STUB_READ_TIMEOUT_MS = 800;
    private static final long STUB_TIMEOUT_DELAY_MS = 1400L;

    private static HttpServer stubServer;
    private static int stubPort;

    private record StubReply(int status, String body, long delayMs) {
    }

    private static final AtomicReference<StubReply> pspResolveReply = new AtomicReference<>();
    private static final AtomicReference<StubReply> cbsDebitReply = new AtomicReference<>();
    private static final AtomicReference<StubReply> cbsCreditReply = new AtomicReference<>();
    private static final AtomicReference<StubReply> cbsReversalReply = new AtomicReference<>();
    private static final AtomicReference<StubReply> cbsStatusReply = new AtomicReference<>();

    private static final AtomicReference<Runnable> onReversalCallback = new AtomicReference<>();

    private static final AtomicInteger pspCalls = new AtomicInteger();
    private static final AtomicInteger debitCalls = new AtomicInteger();
    private static final AtomicInteger creditCalls = new AtomicInteger();
    private static final AtomicInteger reversalCalls = new AtomicInteger();
    private static final AtomicInteger statusCalls = new AtomicInteger();

    @Autowired
    private PaymentOrchestrator orchestrator;

    @Autowired
    private PaymentTransactionRepository transactionRepository;

    @Autowired
    private PaymentHopLogRepository hopLogRepository;

    @BeforeAll
    static void startStubServer() throws IOException {
        stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stubPort = stubServer.getAddress().getPort();
        stubServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        stubServer.createContext("/v1/psp/vpa/resolve", ex -> {
            pspCalls.incrementAndGet();
            writeReply(ex, pspResolveReply.get());
        });
        stubServer.createContext("/v1/cbs/debit", ex -> {
            debitCalls.incrementAndGet();
            writeReply(ex, cbsDebitReply.get());
        });
        stubServer.createContext("/v1/cbs/credit", ex -> {
            creditCalls.incrementAndGet();
            writeReply(ex, cbsCreditReply.get());
        });
        stubServer.createContext("/v1/cbs/reversal", ex -> {
            reversalCalls.incrementAndGet();
            Runnable cb = onReversalCallback.get();
            if (cb != null) {
                cb.run();
            }
            writeReply(ex, cbsReversalReply.get());
        });
        stubServer.createContext("/v1/cbs/status", ex -> {
            statusCalls.incrementAndGet();
            writeReply(ex, cbsStatusReply.get());
        });
        stubServer.start();
    }

    @AfterAll
    static void stopStubServer() {
        if (stubServer != null) {
            stubServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        String baseUrl = "http://127.0.0.1:" + stubPort;
        registry.add("switch.routing.psps.beta.base-url", () -> baseUrl);
        registry.add("switch.routing.psps.beta.status", () -> "ACTIVE");
        registry.add("switch.routing.psps.beta.connect-timeout-ms", () -> "500");
        registry.add("switch.routing.psps.beta.read-timeout-ms", () -> String.valueOf(STUB_READ_TIMEOUT_MS));

        registry.add("switch.routing.psps.suspended.base-url", () -> baseUrl);
        registry.add("switch.routing.psps.suspended.status", () -> "SUSPENDED");

        registry.add("switch.routing.banks.HDFC.base-url", () -> baseUrl);
        registry.add("switch.routing.banks.HDFC.status", () -> "ACTIVE");
        registry.add("switch.routing.banks.HDFC.connect-timeout-ms", () -> "500");
        registry.add("switch.routing.banks.HDFC.read-timeout-ms", () -> String.valueOf(STUB_READ_TIMEOUT_MS));

        registry.add("switch.routing.banks.ICIC.base-url", () -> baseUrl);
        registry.add("switch.routing.banks.ICIC.status", () -> "ACTIVE");
        registry.add("switch.routing.banks.ICIC.connect-timeout-ms", () -> "500");
        registry.add("switch.routing.banks.ICIC.read-timeout-ms", () -> String.valueOf(STUB_READ_TIMEOUT_MS));

        registry.add("switch.routing.banks.DEAD.base-url", () -> "http://127.0.0.1:1");
        registry.add("switch.routing.banks.DEAD.status", () -> "ACTIVE");
        registry.add("switch.routing.banks.DEAD.connect-timeout-ms", () -> "300");
        registry.add("switch.routing.banks.DEAD.read-timeout-ms", () -> "300");

        registry.add("switch.routing.banks.PAUS.base-url", () -> baseUrl);
        registry.add("switch.routing.banks.PAUS.status", () -> "SUSPENDED");
    }

    @BeforeEach
    void resetStubs() {
        pspCalls.set(0);
        debitCalls.set(0);
        creditCalls.set(0);
        reversalCalls.set(0);
        statusCalls.set(0);
        onReversalCallback.set(null);
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"2000000001","ifsc":"ICIC0005678","holderName":"Bob Verma",
                 "responseCode":"00","responseMessage":"OK"}
                """, 0));
        cbsDebitReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":"DR-1","status":"SUCCESS",
                 "responseCode":"00","responseMessage":"Debited",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """, 0));
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":"CR-1","status":"SUCCESS",
                 "responseCode":"00","responseMessage":"Credited",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));
        cbsReversalReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":"RV-1","status":"SUCCESS",
                 "responseCode":"00","responseMessage":"Reversed",
                 "processedAt":"2026-12-28T10:00:03Z"}
                """, 0));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"CREDIT","status":"PENDING",
                 "cbsRefId":null,"responseCode":"U90","responseMessage":"In flight",
                 "processedAt":null}
                """, 0));
    }

    private static void writeReply(HttpExchange ex, StubReply reply) {
        try (ex) {
            try (InputStream is = ex.getRequestBody()) {
                is.readAllBytes();
            }
            if (reply.delayMs() > 0) {
                try {
                    Thread.sleep(reply.delayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            if (bytes.length == 0) {
                ex.sendResponseHeaders(reply.status(), -1);
            } else {
                ex.sendResponseHeaders(reply.status(), bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            }
        } catch (IOException ignored) {
            // Expected when a delayed stub replies after the client has timed out and closed the socket.
        }
    }

    private String newTxnId() {
        return "TXN-" + UUID.randomUUID().toString().substring(0, 12);
    }

    private PaymentRequest payReq(String txnId, String payerIfsc, String payeeVpa, long amountPaise) {
        return new PaymentRequest(
                txnId,
                new PayerDetails("alice@alpha", "1000000001", payerIfsc, "Alice Sharma"),
                payeeVpa,
                amountPaise,
                "INR",
                "Test payment",
                Instant.parse("2026-12-28T10:00:00Z")
        );
    }

    @Test
    void happyPathCompletesAndLogsAllThreeHops() {
        String txnId = newTxnId();
        OrchestrationResult result = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 10_000L));

        assertThat(result.idempotentReplay()).isFalse();
        PaymentResponse resp = result.response();
        assertThat(resp.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(resp.detailedState()).isEqualTo(DetailedState.COMPLETED);
        assertThat(resp.responseCode()).isEqualTo("00");
        assertThat(resp.rrn()).matches("\\d{12}");
        assertThat(resp.payeeName()).isEqualTo("Bob Verma");
        assertThat(resp.debitCbsRefId()).isEqualTo("DR-1");
        assertThat(resp.creditCbsRefId()).isEqualTo("CR-1");
        assertThat(resp.reversalCbsRefId()).isNull();
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.NOT_REQUIRED);

        List<PaymentHopLog> hops = hopLogRepository.findByTxnIdOrderByIdAsc(txnId);
        assertThat(hops).extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT, HopType.CBS_CREDIT);
    }

    @Test
    void rejectsUpfrontSameVpaWithoutPersisting() {
        String txnId = newTxnId();
        assertThatThrownBy(() -> orchestrator.processPay(payReq(txnId, "HDFC0001234", "ALICE@ALPHA", 500L)))
                .isInstanceOf(InvalidPaymentRequestException.class);
        assertThat(transactionRepository.findById(txnId)).isEmpty();
        assertThat(pspCalls.get()).isZero();
    }

    @Test
    void failsFastOnUnknownOrSuspendedPspHandle() {
        String txnId1 = newTxnId();
        PaymentResponse unknown = orchestrator.processPay(payReq(txnId1, "HDFC0001234", "bob@unknown", 500L)).response();
        assertThat(unknown.detailedState()).isEqualTo(DetailedState.ROUTING_FAILED);
        assertThat(unknown.responseCode()).isEqualTo("U16");

        String txnId2 = newTxnId();
        PaymentResponse suspended = orchestrator.processPay(payReq(txnId2, "HDFC0001234", "bob@suspended", 500L)).response();
        assertThat(suspended.detailedState()).isEqualTo(DetailedState.ROUTING_FAILED);
        assertThat(suspended.responseCode()).isEqualTo("U16");
        assertThat(pspCalls.get()).isZero();
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void failsFastOnUnknownPayerBankIfsc() {
        String txnId = newTxnId();
        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "SBIN0001111", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.ROUTING_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U17");
        assertThat(pspCalls.get()).isZero();
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void failsFastBeforeDebitWhenResolvedPayeeBankIsUnregisteredOrSuspended() {
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"3000000001","ifsc":"PAUS0001111","holderName":"Paused Bank",
                 "responseCode":"00","responseMessage":"OK"}
                """, 0));
        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.ROUTING_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U17");
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void handlesPayeeVpaNotFoundAndPsp404AsU28() {
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"NOT_FOUND",
                 "responseCode":"U28","responseMessage":"Not found"}
                """, 0));
        PaymentResponse r1 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r1.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(r1.responseCode()).isEqualTo("U28");

        pspResolveReply.set(new StubReply(404, "{}", 0));
        PaymentResponse r2 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r2.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(r2.responseCode()).isEqualTo("U28");
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void handlesPayeeVpaInactiveAsU29() {
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"INACTIVE",
                 "responseCode":"U29","responseMessage":"Inactive"}
                """, 0));
        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U29");
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void handlesPsp500AndTimeoutAsU91() {
        pspResolveReply.set(new StubReply(500, "{}", 0));
        PaymentResponse r1 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r1.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(r1.responseCode()).isEqualTo("U91");

        pspResolveReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        PaymentResponse r2 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r2.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(r2.responseCode()).isEqualTo("U91");
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void rejectsMalformedActivePspResponseAsU91WithoutDebit() {
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"","ifsc":"IC","holderName":"Bob",
                 "responseCode":"00","responseMessage":"OK"}
                """, 0));
        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.VPA_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U91");
        assertThat(debitCalls.get()).isZero();
    }

    @Test
    void rejectsPostResolveSelfTransferAndLogsVpaResolveHop() {
        String txnId = newTxnId();
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"alias@beta","status":"ACTIVE",
                 "accountNumber":"1000000001","ifsc":"hdfc0001234","holderName":"Alice Sharma",
                 "responseCode":"00","responseMessage":"OK"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "alias@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REJECTED);
        assertThat(resp.responseCode()).isEqualTo("U13");
        assertThat(debitCalls.get()).isZero();
        assertThat(hopLogRepository.findByTxnIdOrderByIdAsc(txnId))
                .extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE);
    }

    @Test
    void handlesDebitBusinessDeclineAndClientError() {
        cbsDebitReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U51","responseMessage":"Insufficient funds",
                 "processedAt":"2026-12-28T10:00:01Z"}
                """, 0));
        PaymentResponse r1 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r1.detailedState()).isEqualTo(DetailedState.DEBIT_FAILED);
        assertThat(r1.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(r1.responseCode()).isEqualTo("U51");

        cbsDebitReply.set(new StubReply(400, "{}", 0));
        PaymentResponse r2 = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(r2.detailedState()).isEqualTo(DetailedState.DEBIT_FAILED);
        assertThat(r2.responseCode()).isEqualTo("U30");
        assertThat(creditCalls.get()).isZero();
    }

    @Test
    void handlesDebitConnectFailureAsU92() {
        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "DEAD0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.DEBIT_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U92");
        assertThat(creditCalls.get()).isZero();
    }

    @Test
    void keepsDebitUnknownOnTimeoutWithoutCallingCredit() {
        cbsDebitReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.DEBIT_UNKNOWN);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.responseCode()).isEqualTo("U90");
        assertThat(creditCalls.get()).isZero();

        var saved = transactionRepository.findById(resp.txnId()).orElseThrow();
        assertThat(saved.getStatusCheckStartedAt()).isNotNull();
        assertThat(saved.getNextStatusCheckAt()).isNotNull();
    }

    @Test
    void autoReversesOnCreditDeclineAndMarksReversed() {
        String txnId = newTxnId();
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(resp.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(resp.responseCode()).isEqualTo("U31");
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(resp.reversalCbsRefId()).isEqualTo("RV-1");
        assertThat(reversalCalls.get()).isEqualTo(1);

        assertThat(hopLogRepository.findByTxnIdOrderByIdAsc(txnId))
                .extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT, HopType.CBS_CREDIT, HopType.CBS_REVERSAL);
    }

    @Test
    void marksReversalFailedWhenReversalIsDeclined() {
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));
        cbsReversalReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U96","responseMessage":"Reversal rejected",
                 "processedAt":"2026-12-28T10:00:03Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSAL_FAILED);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.FAILED);
        assertThat(resp.responseCode()).isEqualTo("U96");
        var saved = transactionRepository.findById(resp.txnId()).orElseThrow();
        assertThat(saved.getReversalAttempts()).isEqualTo(1);
        assertThat(saved.getReversalReason()).startsWith("U31:");
        assertThat(saved.getNextReversalRetryAt()).isNotNull();
    }

    @Test
    void keepsReversalUnknownWhenReversalTimesOut() {
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));
        cbsReversalReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSAL_UNKNOWN);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.PENDING);
        assertThat(resp.responseCode()).isEqualTo("U96");
        var saved = transactionRepository.findById(resp.txnId()).orElseThrow();
        assertThat(saved.getReversalAttempts()).isEqualTo(1);
        assertThat(saved.getReversalReason()).startsWith("U31:");
        assertThat(saved.getReversalStatusCheckStartedAt()).isNotNull();
        assertThat(saved.getNextReversalRetryAt()).isNotNull();
        assertThat(statusCalls.get()).isEqualTo(1);
    }

    @Test
    void marksReversedWhenInlineStatusCheckConfirmsAmbiguousReversalSuccess() {
        String txnId = newTxnId();
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));
        cbsReversalReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"REVERSAL","status":"SUCCESS",
                 "cbsRefId":"RV-INLINE-1","responseCode":"00","responseMessage":"Reversed",
                 "processedAt":"2026-12-29T10:00:03Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(resp.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(resp.reversalCbsRefId()).isEqualTo("RV-INLINE-1");
        assertThat(resp.responseCode()).isEqualTo("U31");
        assertThat(statusCalls.get()).isEqualTo(1);
        assertThat(transactionRepository.findById(txnId).orElseThrow().getNextReversalRetryAt()).isNull();
        assertThat(hopLogRepository.findByTxnIdOrderByIdAsc(txnId))
                .extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT, HopType.CBS_CREDIT,
                        HopType.CBS_REVERSAL, HopType.CBS_STATUS_CHECK);
    }

    @Test
    void marksReversalFailedWhenInlineStatusCheckConfirmsAmbiguousReversalFailed() {
        String txnId = newTxnId();
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));
        cbsReversalReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"REVERSAL","status":"FAILED",
                 "cbsRefId":null,"responseCode":"U96","responseMessage":"Reversal rejected",
                 "processedAt":"2026-12-29T10:00:03Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSAL_FAILED);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.FAILED);
        assertThat(resp.responseCode()).isEqualTo("U96");
        assertThat(statusCalls.get()).isEqualTo(1);
        assertThat(transactionRepository.findById(txnId).orElseThrow().getNextReversalRetryAt()).isNotNull();
    }

    @Test
    void keepsCreditUnknownOnTimeoutWithoutAutoReversal() {
        cbsCreditReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.responseCode()).isEqualTo("U90");
        assertThat(reversalCalls.get()).isZero();

        var saved = transactionRepository.findById(resp.txnId()).orElseThrow();
        assertThat(saved.getStatusCheckStartedAt()).isNotNull();
        assertThat(saved.getNextStatusCheckAt()).isNotNull();
    }

    @Test
    void executesDebitAndCreditExplicitlyForOnUsSameBankTransfer() {
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"1000000099","ifsc":"HDFC0009999","holderName":"Same Bank Bob",
                 "responseCode":"00","responseMessage":"OK"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.COMPLETED);
        assertThat(debitCalls.get()).isEqualTo(1);
        assertThat(creditCalls.get()).isEqualTo(1);
    }

    @Test
    void replaysIdempotentlyWithCaseNormalizedFields() {
        String txnId = newTxnId();
        OrchestrationResult first = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 2500L));
        OrchestrationResult second = orchestrator.processPay(payReq(txnId, "hdfc0001234", "bob@BETA", 2500L));

        assertThat(first.idempotentReplay()).isFalse();
        assertThat(second.idempotentReplay()).isTrue();
        assertThat(second.response().rrn()).isEqualTo(first.response().rrn());
        assertThat(pspCalls.get()).isEqualTo(1);
        assertThat(debitCalls.get()).isEqualTo(1);
        assertThat(creditCalls.get()).isEqualTo(1);
    }

    @Test
    void throwsIdempotencyConflictForMismatchedPayload() {
        String txnId = newTxnId();
        orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 2500L));

        assertThatThrownBy(() -> orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 9999L)))
                .isInstanceOf(IdempotencyConflictException.class);
        assertThat(debitCalls.get()).isEqualTo(1);
    }

    @Test
    void handlesConcurrentDuplicateTxnIdWithoutDoubleDebit() throws Exception {
        String txnId = newTxnId();
        pspResolveReply.set(new StubReply(200, """
                {"txnId":"T","vpa":"bob@beta","status":"ACTIVE",
                 "accountNumber":"2000000001","ifsc":"ICIC0005678","holderName":"Bob Verma",
                 "responseCode":"00","responseMessage":"OK"}
                """, 100));

        CountDownLatch startGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<OrchestrationResult> f1 = pool.submit(() -> {
                startGate.await();
                return orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 1200L));
            });
            Future<OrchestrationResult> f2 = pool.submit(() -> {
                startGate.await();
                return orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 1200L));
            });
            startGate.countDown();

            OrchestrationResult r1 = f1.get();
            OrchestrationResult r2 = f2.get();

            assertThat(List.of(r1.idempotentReplay(), r2.idempotentReplay()))
                    .containsExactlyInAnyOrder(false, true);
            assertThat(debitCalls.get()).isEqualTo(1);
            assertThat(creditCalls.get()).isEqualTo(1);
        }
    }

    @Test
    void getStatusReturnsPersistedTransactionOrThrowsNotFound() {
        String txnId = newTxnId();
        PaymentResponse created = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 750L)).response();
        PaymentResponse fetched = orchestrator.getStatus(txnId);

        assertThat(fetched.txnId()).isEqualTo(txnId);
        assertThat(fetched.rrn()).isEqualTo(created.rrn());
        assertThat(fetched.status()).isEqualTo(PaymentStatus.COMPLETED);

        assertThatThrownBy(() -> orchestrator.getStatus("DOES-NOT-EXIST"))
                .isInstanceOf(PaymentNotFoundException.class);
    }

    @Test
    void keepsCreditUnknownWithoutAutoReversalOnMalformedEmptyJsonObject200() {
        cbsCreditReply.set(new StubReply(200, "{}", 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(resp.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(resp.responseCode()).isEqualTo("U90");
        assertThat(reversalCalls.get()).isZero();

        var saved = transactionRepository.findById(resp.txnId()).orElseThrow();
        assertThat(saved.getStatusCheckStartedAt()).isNotNull();
        assertThat(saved.getNextStatusCheckAt()).isNotNull();
    }

    @Test
    void autoReversesAndTruncatesWhenCreditFailureMessageExceedsColumnLength() {
        String txnId = newTxnId();
        String longMsg = "X".repeat(300);
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"%s",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """.formatted(longMsg), 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(reversalCalls.get()).isEqualTo(1);

        var saved = transactionRepository.findById(txnId).orElseThrow();
        assertThat(saved.getReversalReason()).hasSize(255).startsWith("U31: ");
        assertThat(saved.getResponseMessage()).hasSize(255);
    }

    @Test
    void persistsPreCallReversalLeaseBeforeInvokingReversalEndpoint() {
        String txnId = newTxnId();
        cbsCreditReply.set(new StubReply(200, """
                {"txnId":"T","cbsRefId":null,"status":"FAILED",
                 "responseCode":"U31","responseMessage":"Account frozen",
                 "processedAt":"2026-12-28T10:00:02Z"}
                """, 0));

        AtomicReference<Instant> leaseDuringCall = new AtomicReference<>();
        AtomicReference<DetailedState> stateDuringCall = new AtomicReference<>();
        onReversalCallback.set(() -> {
            var inFlight = transactionRepository.findById(txnId).orElseThrow();
            stateDuringCall.set(inFlight.getDetailedState());
            leaseDuringCall.set(inFlight.getNextReversalRetryAt());
        });

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(stateDuringCall.get()).isEqualTo(DetailedState.REVERSAL_PENDING);
        assertThat(leaseDuringCall.get()).isNotNull().isAfter(Instant.now());
        assertThat(transactionRepository.findById(txnId).orElseThrow().getNextReversalRetryAt()).isNull();
    }

    @Test
    void proceedsToCreditWhenInlineStatusCheckConfirmsAmbiguousDebitSuccess() {
        String txnId = newTxnId();
        cbsDebitReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"DEBIT","status":"SUCCESS",
                 "cbsRefId":"DR-INLINE-1","responseCode":"00","responseMessage":"Debited",
                 "processedAt":"2026-12-29T10:00:01Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(txnId, "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.COMPLETED);
        assertThat(resp.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(resp.debitCbsRefId()).isEqualTo("DR-INLINE-1");
        assertThat(resp.creditCbsRefId()).isEqualTo("CR-1");
        assertThat(statusCalls.get()).isEqualTo(1);
        assertThat(creditCalls.get()).isEqualTo(1);
        assertThat(hopLogRepository.findByTxnIdOrderByIdAsc(txnId))
                .extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT, HopType.CBS_STATUS_CHECK, HopType.CBS_CREDIT);
    }

    @Test
    void failsDebitWhenInlineStatusCheckConfirmsAmbiguousDebitFailed() {
        cbsDebitReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"DEBIT","status":"FAILED",
                 "cbsRefId":"DR-FAIL-1","responseCode":"U51","responseMessage":"Insufficient funds",
                 "processedAt":"2026-12-29T10:00:01Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.DEBIT_FAILED);
        assertThat(resp.responseCode()).isEqualTo("U51");
        assertThat(creditCalls.get()).isZero();
    }

    @Test
    void completesImmediatelyWhenInlineStatusCheckConfirmsAmbiguousCreditSuccess() {
        cbsCreditReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"CREDIT","status":"SUCCESS",
                 "cbsRefId":"CR-INLINE-1","responseCode":"00","responseMessage":"Credited",
                 "processedAt":"2026-12-29T10:00:02Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.COMPLETED);
        assertThat(resp.creditCbsRefId()).isEqualTo("CR-INLINE-1");
        assertThat(reversalCalls.get()).isZero();
        assertThat(statusCalls.get()).isEqualTo(1);
    }

    @Test
    void autoReversesWhenInlineStatusCheckConfirmsAmbiguousCreditFailed() {
        cbsCreditReply.set(new StubReply(200, "{}", STUB_TIMEOUT_DELAY_MS));
        cbsStatusReply.set(new StubReply(200, """
                {"txnId":"T","operation":"CREDIT","status":"FAILED",
                 "cbsRefId":"CR-FAIL-1","responseCode":"U31","responseMessage":"Frozen",
                 "processedAt":"2026-12-29T10:00:02Z"}
                """, 0));

        PaymentResponse resp = orchestrator.processPay(payReq(newTxnId(), "HDFC0001234", "bob@beta", 500L)).response();
        assertThat(resp.detailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(resp.responseCode()).isEqualTo("U31");
        assertThat(resp.reversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(reversalCalls.get()).isEqualTo(1);
    }
}
