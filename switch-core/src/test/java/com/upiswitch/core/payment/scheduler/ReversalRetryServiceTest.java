package com.upiswitch.core.payment.scheduler;

import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.config.ReversalRetryProperties;
import com.upiswitch.core.gateway.DownstreamExecutor;
import com.upiswitch.core.gateway.DownstreamResult;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import com.upiswitch.core.payment.service.PaymentTransactionService;
import com.upiswitch.core.registry.cbs.CbsEntry;
import com.upiswitch.core.registry.cbs.CbsRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:switchretrytest;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "switch.reversal-retry.enabled=false",
        "switch.reversal-retry.initial-delay-ms=1000",
        "switch.reversal-retry.max-attempts=3"
})
class ReversalRetryServiceTest {

    @Autowired
    private ReversalRetryService retryService;

    @Autowired
    private PaymentTransactionRepository repository;

    @Autowired
    private PaymentTransactionService transactionService;

    @Autowired
    private ReversalRetryProperties properties;

    @MockitoBean
    private CbsRegistry cbsRegistry;

    @MockitoBean
    private DownstreamExecutor downstreamExecutor;

    private final CbsEntry hdfcEntry = new CbsEntry(
            "HDFC", "http://localhost:9081", ParticipantStatus.ACTIVE, 2000, 5000);

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        when(cbsRegistry.findActive("HDFC")).thenReturn(Optional.of(hdfcEntry));
    }

    private PaymentTransaction saveTxn(DetailedState state, int attempts, Instant nextRetryAt, String reason) {
        Instant now = Instant.now();
        PaymentTransaction txn = new PaymentTransaction();
        txn.setTxnId("TXN-" + UUID.randomUUID().toString().substring(0, 10));
        txn.setRrn(String.format("%012d", Math.abs(UUID.randomUUID().getMostSignificantBits()) % 1_000_000_000_000L));
        txn.setPayerVpa("alice@alpha");
        txn.setPayerAccountNumber("1000000001");
        txn.setPayerIfsc("HDFC0001234");
        txn.setPayerName("Alice");
        txn.setPayeeVpa("bob@beta");
        txn.setPayeeAccountNumber("2000000999");
        txn.setPayeeIfsc("ICIC0005678");
        txn.setPayeeName("Frozen");
        txn.setAmountPaise(5000L);
        txn.setCurrency("INR");
        txn.setStatus(PaymentStatus.PENDING);
        txn.setDetailedState(state);
        txn.setResponseCode("U96");
        txn.setResponseMessage("Reversal pending");
        txn.setDebitCbsRefId("DR-1");
        txn.setReversalStatus(state == DetailedState.REVERSAL_FAILED ? ReversalStatus.FAILED : ReversalStatus.PENDING);
        txn.setReversalReason(reason);
        txn.setReversalAttempts(attempts);
        if (state == DetailedState.REVERSAL_UNKNOWN) {
            txn.setReversalStatusCheckStartedAt(now);
        }
        txn.setNextReversalRetryAt(nextRetryAt);
        txn.setCreatedAt(now);
        txn.setUpdatedAt(now);
        return transactionService.saveState(txn);
    }

    @Test
    void retriesDueReversalFailedAndMarksReversedOnSuccess() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_FAILED, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-99", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        int processed = retryService.retryDueReversals();
        assertThat(processed).isEqualTo(1);

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-99");
        assertThat(updated.getReversalAttempts()).isEqualTo(2);
        assertThat(updated.getNextReversalRetryAt()).isNull();
        assertThat(updated.getResponseCode()).isEqualTo("U31");
    }

    @Test
    void retriesDueReversalPendingAndMovesToUnknownWhenStillAmbiguous() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_PENDING, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ambiguous<>(null, "timeout", 5000L));

        retryService.retryDueReversals();

        verify(downstreamExecutor, never()).reverse(any(), any(), any());
        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSAL_UNKNOWN);
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.PENDING);
        assertThat(updated.getReversalStatusCheckStartedAt()).isNotNull();
        assertThat(updated.getReversalAttempts()).isEqualTo(2);
        assertThat(updated.getNextReversalRetryAt()).isAfter(Instant.now());
        assertThat(updated.getResponseCode()).isEqualTo("U96");
    }

    @Test
    void marksReversalUnknownAsReversedWhenStatusCheckConfirmsSuccessWithoutCallingReverse() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_UNKNOWN, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.REVERSAL,
                                CbsTxnQueryStatus.SUCCESS, "RV-CHECK-1", "00", "Reversed", Instant.now()),
                        200, 12L));

        int processed = retryService.retryDueReversals();
        assertThat(processed).isEqualTo(1);

        verify(downstreamExecutor, never()).reverse(any(), any(), any());
        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getReversalStatusCheckStartedAt()).isNull();
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-CHECK-1");
        assertThat(updated.getReversalAttempts()).isEqualTo(2);
        assertThat(updated.getNextReversalRetryAt()).isNull();
        assertThat(updated.getResponseCode()).isEqualTo("U31");
    }

    @Test
    void keepsReversalUnknownWhenStatusCheckReportsPending() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_UNKNOWN, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.REVERSAL,
                                CbsTxnQueryStatus.PENDING, null, "U90", "In flight", null),
                        200, 12L));

        retryService.retryDueReversals();

        verify(downstreamExecutor, never()).reverse(any(), any(), any());
        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSAL_UNKNOWN);
        assertThat(updated.getReversalAttempts()).isEqualTo(2);
        assertThat(updated.getNextReversalRetryAt()).isAfter(Instant.now());
    }

    @Test
    void retriesReverseWhenStatusCheckConfirmsReversalUnknownFailed() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_UNKNOWN, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.REVERSAL,
                                CbsTxnQueryStatus.FAILED, null, "U96", "Declined", Instant.now()),
                        200, 12L));
        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-RETRY", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        retryService.retryDueReversals();

        verify(downstreamExecutor).checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any());
        verify(downstreamExecutor).reverse(eq(txn.getTxnId()), eq(hdfcEntry), any());
        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-RETRY");
        assertThat(updated.getResponseCode()).isEqualTo("U31");
    }

    @Test
    void respectsNotFoundGraceWindowMeasuredFromReversalStatusCheckStartedAt() {
        PaymentTransaction insideGrace = saveTxn(
                DetailedState.REVERSAL_UNKNOWN, 1, Instant.now().minusSeconds(5), "U31: Account frozen");
        insideGrace.setCreatedAt(Instant.now().minusSeconds(60));
        insideGrace.setReversalStatusCheckStartedAt(Instant.now().minusSeconds(5));
        insideGrace = repository.saveAndFlush(insideGrace);
        when(downstreamExecutor.checkTxnStatus(eq(insideGrace.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(insideGrace.getTxnId(), CbsTxnOperation.REVERSAL,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));

        retryService.retryDueReversals();

        verify(downstreamExecutor, never()).reverse(eq(insideGrace.getTxnId()), any(), any());
        assertThat(repository.findById(insideGrace.getTxnId()).orElseThrow().getDetailedState())
                .isEqualTo(DetailedState.REVERSAL_UNKNOWN);

        PaymentTransaction pastGrace = saveTxn(
                DetailedState.REVERSAL_UNKNOWN, 1, Instant.now().minusSeconds(5), "U31: Account frozen");
        pastGrace.setReversalStatusCheckStartedAt(Instant.now().minusSeconds(60));
        pastGrace = repository.saveAndFlush(pastGrace);
        when(downstreamExecutor.checkTxnStatus(eq(pastGrace.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(pastGrace.getTxnId(), CbsTxnOperation.REVERSAL,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));
        when(downstreamExecutor.reverse(eq(pastGrace.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(pastGrace.getTxnId(), "RV-NG", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 10L));

        retryService.retryDueReversals();

        verify(downstreamExecutor).reverse(eq(pastGrace.getTxnId()), eq(hdfcEntry), any());
        PaymentTransaction pastGraceAfter = repository.findById(pastGrace.getTxnId()).orElseThrow();
        assertThat(pastGraceAfter.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(pastGraceAfter.getReversalStatusCheckStartedAt()).isNull();
    }

    @Test
    void skipsStatusCheckForFreshReversalHandoffWithZeroAttempts() {
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_PENDING, 0, Instant.now().minusSeconds(1), "U31: Account frozen");
        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-FIRST", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 10L));

        retryService.retryTransaction(txn);

        verify(downstreamExecutor, never()).checkTxnStatus(any(), any(), any());
        verify(downstreamExecutor).reverse(eq(txn.getTxnId()), eq(hdfcEntry), any());
        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getReversalAttempts()).isEqualTo(1);
    }

    @Test
    void keepsRetryingPastMaxAttemptsAtCappedBackoff() {
        assertThat(properties.effectiveMaxAttempts()).isEqualTo(3);
        PaymentTransaction txn = saveTxn(
                DetailedState.REVERSAL_FAILED, 3, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.ClientError<>(400, "Bad Request", 20L));

        retryService.retryDueReversals();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSAL_FAILED);
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.FAILED);
        assertThat(updated.getReversalAttempts()).isEqualTo(4);
        assertThat(updated.getNextReversalRetryAt()).isNotNull().isAfter(Instant.now());
    }

    @Test
    void neverTouchesAmbiguousDebitOrCreditOrNotYetDueRows() {
        saveTxn(DetailedState.DEBIT_PENDING, 0, Instant.now().minusSeconds(10), null);
        saveTxn(DetailedState.DEBIT_UNKNOWN, 0, Instant.now().minusSeconds(10), null);
        saveTxn(DetailedState.CREDIT_PENDING, 0, Instant.now().minusSeconds(10), null);
        saveTxn(DetailedState.CREDIT_UNKNOWN, 0, Instant.now().minusSeconds(10), null);
        saveTxn(DetailedState.REVERSAL_FAILED, 1, Instant.now().plusSeconds(60), "U31: Account frozen");

        int processed = retryService.retryDueReversals();

        assertThat(processed).isZero();
        verifyNoInteractions(downstreamExecutor);
    }

    @Test
    void backsOffWithoutDowngradingReversalUnknownWhenPayerCbsIsUnavailable() {
        when(cbsRegistry.findActive("HDFC")).thenReturn(Optional.empty());
        PaymentTransaction pendingAmbiguous = saveTxn(
                DetailedState.REVERSAL_PENDING, 1, Instant.now().minusSeconds(5), "U31: Account frozen");
        PaymentTransaction failed = saveTxn(
                DetailedState.REVERSAL_FAILED, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        retryService.retryDueReversals();

        verifyNoInteractions(downstreamExecutor);
        PaymentTransaction ambiguousAfter = repository.findById(pendingAmbiguous.getTxnId()).orElseThrow();
        assertThat(ambiguousAfter.getDetailedState()).isEqualTo(DetailedState.REVERSAL_UNKNOWN);
        assertThat(ambiguousAfter.getReversalStatus()).isEqualTo(ReversalStatus.PENDING);
        assertThat(ambiguousAfter.getReversalStatusCheckStartedAt()).isNotNull();
        assertThat(ambiguousAfter.getReversalAttempts()).isEqualTo(2);
        assertThat(ambiguousAfter.getNextReversalRetryAt()).isAfter(Instant.now());

        PaymentTransaction failedAfter = repository.findById(failed.getTxnId()).orElseThrow();
        assertThat(failedAfter.getDetailedState()).isEqualTo(DetailedState.REVERSAL_FAILED);
        assertThat(failedAfter.getReversalStatus()).isEqualTo(ReversalStatus.FAILED);
        assertThat(failedAfter.getReversalAttempts()).isEqualTo(2);
        assertThat(failedAfter.getNextReversalRetryAt()).isAfter(Instant.now());
    }

    @Test
    void isolatesPerRowFailureAndContinuesRemainingDueReversals() {
        PaymentTransaction first = saveTxn(
                DetailedState.REVERSAL_FAILED, 1, Instant.now().minusSeconds(10), "U31: Account frozen");
        PaymentTransaction second = saveTxn(
                DetailedState.REVERSAL_FAILED, 1, Instant.now().minusSeconds(5), "U31: Account frozen");

        when(downstreamExecutor.reverse(eq(first.getTxnId()), eq(hdfcEntry), any()))
                .thenThrow(new RuntimeException("boom"));
        when(downstreamExecutor.reverse(eq(second.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(second.getTxnId(), "RV-2", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 10L));

        int processed = retryService.retryDueReversals();

        assertThat(processed).isEqualTo(1);
        PaymentTransaction firstAfter = repository.findById(first.getTxnId()).orElseThrow();
        assertThat(firstAfter.getReversalAttempts()).isEqualTo(2);
        assertThat(firstAfter.getNextReversalRetryAt()).isAfter(Instant.now());

        PaymentTransaction secondAfter = repository.findById(second.getTxnId()).orElseThrow();
        assertThat(secondAfter.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(secondAfter.getReversalCbsRefId()).isEqualTo("RV-2");
    }
}
