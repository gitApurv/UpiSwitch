package com.upiswitch.core.payment.scheduler;

import com.upiswitch.contracts.dto.cbs.CbsTxnResponse;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusRequest;
import com.upiswitch.contracts.dto.cbs.CbsTxnStatusResponse;
import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;
import com.upiswitch.contracts.enums.CbsTxnStatus;
import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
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
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:switchstatuschecktest;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "switch.reversal-retry.enabled=false",
        "switch.status-check.enabled=false",
        "switch.status-check.initial-delay-ms=1000",
        "switch.status-check.max-attempts=3",
        "switch.status-check.not-found-grace-ms=30000",
        "switch.status-check.not-found-min-attempts=2"
})
class StatusCheckReconciliationServiceTest {

    @Autowired
    private StatusCheckReconciliationService reconciliationService;

    @Autowired
    private PaymentTransactionRepository repository;

    @Autowired
    private PaymentTransactionService transactionService;

    @MockitoBean
    private CbsRegistry cbsRegistry;

    @MockitoBean
    private DownstreamExecutor downstreamExecutor;

    private final CbsEntry hdfcEntry = new CbsEntry(
            "HDFC", "http://localhost:9081", ParticipantStatus.ACTIVE, 2000, 5000);
    private final CbsEntry icicEntry = new CbsEntry(
            "ICIC", "http://localhost:9082", ParticipantStatus.ACTIVE, 2000, 5000);

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        when(cbsRegistry.findActive("HDFC")).thenReturn(Optional.of(hdfcEntry));
        when(cbsRegistry.findActive("ICIC")).thenReturn(Optional.of(icicEntry));
    }

    private PaymentTransaction saveTxn(
            DetailedState state,
            int attempts,
            Instant nextCheckAt,
            Instant createdAt) {
        PaymentTransaction txn = new PaymentTransaction();
        txn.setTxnId("TXN-" + UUID.randomUUID().toString().substring(0, 10));
        txn.setRrn(String.format("%012d", Math.abs(UUID.randomUUID().getMostSignificantBits()) % 1_000_000_000_000L));
        txn.setPayerVpa("alice@alpha");
        txn.setPayerAccountNumber("1000000001");
        txn.setPayerIfsc("HDFC0001234");
        txn.setPayerName("Alice");
        txn.setPayeeVpa("bob@beta");
        txn.setPayeeAccountNumber("2000000888");
        txn.setPayeeIfsc("ICIC0005678");
        txn.setPayeeName("Slow Bob");
        txn.setAmountPaise(1500L);
        txn.setCurrency("INR");
        txn.setStatus(PaymentStatus.PENDING);
        txn.setDetailedState(state);
        txn.setResponseCode("U90");
        txn.setResponseMessage("Ambiguous");
        if (state == DetailedState.CREDIT_PENDING || state == DetailedState.CREDIT_UNKNOWN) {
            txn.setDebitCbsRefId("DR-1");
        }
        if (state == DetailedState.DEBIT_UNKNOWN || state == DetailedState.CREDIT_UNKNOWN) {
            txn.setStatusCheckStartedAt(createdAt);
        }
        txn.setReversalStatus(ReversalStatus.NOT_REQUIRED);
        txn.setReversalAttempts(0);
        txn.setStatusCheckAttempts(attempts);
        txn.setNextStatusCheckAt(nextCheckAt);
        txn.setCreatedAt(createdAt);
        txn.setUpdatedAt(createdAt);
        return transactionService.saveState(txn);
    }

    @Test
    void creditUnknownSuccessMarksCompletedAndClearsNextCheck() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(40));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any(CbsTxnStatusRequest.class)))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.SUCCESS, "CR-77", "00", "Posted", Instant.now()),
                        200, 12L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.COMPLETED);
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(updated.getResponseCode()).isEqualTo("00");
        assertThat(updated.getCreditCbsRefId()).isEqualTo("CR-77");
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void creditUnknownFailedHandsOffToReversal() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(40));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.FAILED, "CR-F1", "U31", "Frozen", Instant.now()),
                        200, 10L));
        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-55", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getResponseCode()).isEqualTo("U31");
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-55");
    }

    @Test
    void creditUnknownNotFoundInsideGraceWindowStaysPendingAndReschedules() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 1, Instant.now().minusSeconds(1), Instant.now().minusSeconds(5));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(2);
        assertThat(updated.getNextStatusCheckAt()).isAfter(Instant.now());
        verify(downstreamExecutor, never()).reverse(any(), any(), any());
    }

    @Test
    void creditUnknownNotFoundAfterGraceWindowTriggersReversal() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 1, Instant.now().minusSeconds(1), Instant.now().minusSeconds(45));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));
        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-66", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-66");
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void debitUnknownSuccessAutoReversesDebit() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(40));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.DEBIT,
                                CbsTxnQueryStatus.SUCCESS, "DR-99", "00", "Debited", Instant.now()),
                        200, 10L));
        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-99", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(updated.getResponseCode()).isEqualTo("U90");
        assertThat(updated.getDebitCbsRefId()).isEqualTo("DR-99");
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-99");
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void debitUnknownFailedMarksDebitFailed() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(40));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.DEBIT,
                                CbsTxnQueryStatus.FAILED, "DR-F1", "U51", "Insufficient funds", Instant.now()),
                        200, 10L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.DEBIT_FAILED);
        assertThat(updated.getResponseCode()).isEqualTo("U51");
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void creditUnknownKeepsPollingPastMaxAttemptsAtCappedBackoff() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 5, Instant.now().minusSeconds(1), Instant.now().minusSeconds(300));
        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.PENDING, null, "U90", "Processing", null),
                        200, 10L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);
        PaymentTransaction after = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(after.getDetailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(after.getStatusCheckAttempts()).isEqualTo(6);
        assertThat(after.getNextStatusCheckAt()).isNotNull().isAfter(Instant.now());
    }

    @Test
    void ignoresRowsWithNullNextStatusCheckAt() {
        PaymentTransaction pending = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 0, null, Instant.now().minusSeconds(60));
        pending.setUpdatedAt(Instant.now().minusSeconds(60));
        repository.saveAndFlush(pending);

        PaymentTransaction debitPending = saveTxn(
                DetailedState.DEBIT_PENDING, 0, null, Instant.now().minusSeconds(60));
        debitPending.setUpdatedAt(Instant.now().minusSeconds(60));
        repository.saveAndFlush(debitPending);

        PaymentTransaction creditPending = saveTxn(
                DetailedState.CREDIT_PENDING, 0, null, Instant.now().minusSeconds(60));
        creditPending.setUpdatedAt(Instant.now().minusSeconds(60));
        repository.saveAndFlush(creditPending);

        assertThat(reconciliationService.reconcileDueTransactions()).isZero();
        verify(downstreamExecutor, never()).checkTxnStatus(any(), any(), any());
    }

    @Test
    void leavesActiveDebitPendingUntouchedWhileLeaseIsValid() {
        saveTxn(DetailedState.DEBIT_PENDING, 0, Instant.now().plusSeconds(30), Instant.now().minusSeconds(60));

        assertThat(reconciliationService.reconcileDueTransactions()).isZero();
        verify(downstreamExecutor, never()).checkTxnStatus(any(), any(), any());
    }

    @Test
    void promotesExpiredDebitPendingToDebitUnknownAndReconciles() {
        PaymentTransaction expired = saveTxn(
                DetailedState.DEBIT_PENDING, 0, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        when(downstreamExecutor.checkTxnStatus(eq(expired.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(expired.getTxnId(), CbsTxnOperation.DEBIT,
                                CbsTxnQueryStatus.PENDING, null, "U90", "Processing", null),
                        200, 10L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);
        verify(downstreamExecutor).checkTxnStatus(eq(expired.getTxnId()), eq(hdfcEntry), any());

        PaymentTransaction updated = repository.findById(expired.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.DEBIT_UNKNOWN);
        assertThat(updated.getResponseCode()).isEqualTo("U90");
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(1);
        assertThat(updated.getStatusCheckStartedAt()).isNotNull();
        assertThat(updated.getNextStatusCheckAt()).isAfter(Instant.now());
    }

    @Test
    void measuresNotFoundGraceFromStatusCheckStartedAtNotCreatedAt() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        txn.setStatusCheckStartedAt(Instant.now().minusSeconds(5));
        txn = repository.saveAndFlush(txn);

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.DEBIT,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.DEBIT_UNKNOWN);
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(2);
        assertThat(updated.getNextStatusCheckAt()).isAfter(Instant.now());
    }

    @Test
    void leavesActiveDebitedUntouchedWhileLeaseIsValid() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBITED, 0, Instant.now().plusSeconds(30), Instant.now().minusSeconds(60));
        txn.setDebitCbsRefId("DR-ACTIVE");
        repository.saveAndFlush(txn);

        assertThat(reconciliationService.reconcileDueTransactions()).isZero();
        verify(downstreamExecutor, never()).reverse(any(), any(), any());
        verify(downstreamExecutor, never()).checkTxnStatus(any(), any(), any());
    }

    @Test
    void autoReversesExpiredDebitedTransaction() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBITED, 0, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        txn.setDebitCbsRefId("DR-STALE");
        txn = repository.saveAndFlush(txn);

        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-STALE", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(updated.getResponseCode()).isEqualTo("U90");
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-STALE");
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void debitUnknownKeepsPollingPastMaxAttemptsAtCappedBackoff() {
        PaymentTransaction txn = saveTxn(
                DetailedState.DEBIT_UNKNOWN, 5, Instant.now().minusSeconds(1), Instant.now().minusSeconds(300));

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.DEBIT,
                                CbsTxnQueryStatus.PENDING, null, "U90", "Processing", null),
                        200, 10L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.DEBIT_UNKNOWN);
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(6);
        assertThat(updated.getNextStatusCheckAt()).isNotNull().isAfter(Instant.now());
    }

    @Test
    void leavesActiveCreditPendingUntouchedWhileLeaseIsValid() {
        saveTxn(DetailedState.CREDIT_PENDING, 0, Instant.now().plusSeconds(30), Instant.now().minusSeconds(60));

        assertThat(reconciliationService.reconcileDueTransactions()).isZero();
        verify(downstreamExecutor, never()).checkTxnStatus(any(), any(), any());
    }

    @Test
    void promotesExpiredCreditPendingToCreditUnknownAndReconciles() {
        PaymentTransaction expired = saveTxn(
                DetailedState.CREDIT_PENDING, 0, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        when(downstreamExecutor.checkTxnStatus(eq(expired.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(expired.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.PENDING, null, "U90", "Processing", null),
                        200, 10L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);
        verify(downstreamExecutor).checkTxnStatus(eq(expired.getTxnId()), eq(icicEntry), any());

        PaymentTransaction updated = repository.findById(expired.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(updated.getResponseCode()).isEqualTo("U90");
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(1);
        assertThat(updated.getStatusCheckStartedAt()).isNotNull();
        assertThat(updated.getNextStatusCheckAt()).isAfter(Instant.now());
    }

    @Test
    void leavesActiveCreditFailedUntouchedWhileLeaseIsValid() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_FAILED, 0, Instant.now().plusSeconds(30), Instant.now().minusSeconds(60));
        txn.setDebitCbsRefId("DR-CF-ACTIVE");
        txn.setResponseCode("U31");
        txn.setResponseMessage("Account frozen");
        repository.saveAndFlush(txn);

        assertThat(reconciliationService.reconcileDueTransactions()).isZero();
        verify(downstreamExecutor, never()).reverse(any(), any(), any());
    }

    @Test
    void autoReversesExpiredCreditFailedTransactionPreservingCode() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_FAILED, 0, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        txn.setDebitCbsRefId("DR-CF-STALE");
        txn.setResponseCode("U31");
        txn.setResponseMessage("Account frozen");
        txn = repository.saveAndFlush(txn);

        when(downstreamExecutor.reverse(eq(txn.getTxnId()), eq(hdfcEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnResponse(txn.getTxnId(), "RV-CF-STALE", CbsTxnStatus.SUCCESS, "00", "Reversed", Instant.now()),
                        200, 15L));

        assertThat(reconciliationService.reconcileDueTransactions()).isEqualTo(1);

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.REVERSED);
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(updated.getResponseCode()).isEqualTo("U31");
        assertThat(updated.getReversalCbsRefId()).isEqualTo("RV-CF-STALE");
        assertThat(updated.getReversalStatus()).isEqualTo(ReversalStatus.SUCCESS);
        assertThat(updated.getNextStatusCheckAt()).isNull();
    }

    @Test
    void measuresCreditNotFoundGraceFromStatusCheckStartedAtNotCreatedAt() {
        PaymentTransaction txn = saveTxn(
                DetailedState.CREDIT_UNKNOWN, 1, Instant.now().minusSeconds(5), Instant.now().minusSeconds(60));
        txn.setStatusCheckStartedAt(Instant.now().minusSeconds(5));
        txn = repository.saveAndFlush(txn);

        when(downstreamExecutor.checkTxnStatus(eq(txn.getTxnId()), eq(icicEntry), any()))
                .thenReturn(new DownstreamResult.Ok<>(
                        new CbsTxnStatusResponse(txn.getTxnId(), CbsTxnOperation.CREDIT,
                                CbsTxnQueryStatus.NOT_FOUND, null, "U04", "Not found", null),
                        200, 10L));

        reconciliationService.reconcileDueTransactions();

        PaymentTransaction updated = repository.findById(txn.getTxnId()).orElseThrow();
        assertThat(updated.getDetailedState()).isEqualTo(DetailedState.CREDIT_UNKNOWN);
        assertThat(updated.getStatusCheckAttempts()).isEqualTo(2);
        assertThat(updated.getNextStatusCheckAt()).isAfter(Instant.now());
        verify(downstreamExecutor, never()).reverse(any(), any(), any());
    }
}
