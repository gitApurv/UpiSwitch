package com.upiswitch.core.dashboard;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.dashboard.dto.DashboardTransactionsResponse;
import com.upiswitch.core.dashboard.dto.TransactionDetailDto;
import com.upiswitch.core.payment.exception.PaymentNotFoundException;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.model.PaymentTransaction;
import com.upiswitch.core.payment.repository.PaymentHopLogRepository;
import com.upiswitch.core.payment.repository.PaymentTransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import(DashboardService.class)
class DashboardServiceTest {

    @Autowired
    private DashboardService dashboardService;

    @Autowired
    private PaymentTransactionRepository transactionRepository;

    @Autowired
    private PaymentHopLogRepository hopLogRepository;

    private PaymentTransaction saveTxn(
            String txnId,
            String rrn,
            PaymentStatus status,
            DetailedState detailedState,
            String responseCode,
            Instant createdAt) {
        PaymentTransaction txn = new PaymentTransaction();
        txn.setTxnId(txnId);
        txn.setRrn(rrn);
        txn.setPayerVpa("alice@alpha");
        txn.setPayerAccountNumber("1000000001");
        txn.setPayerIfsc("HDFC0001234");
        txn.setPayerName("Alice Sharma");
        txn.setPayeeVpa("bob@beta");
        if (detailedState != DetailedState.ROUTING_FAILED) {
            txn.setPayeeAccountNumber("2000000001");
            txn.setPayeeIfsc("ICIC0005678");
            txn.setPayeeName("Bob Verma");
        }
        txn.setAmountPaise(10_050L);
        txn.setCurrency("INR");
        txn.setNote("Dinner split");
        txn.setStatus(status);
        txn.setDetailedState(detailedState);
        txn.setResponseCode(responseCode);
        txn.setResponseMessage(detailedState.name());
        txn.setReversalStatus(ReversalStatus.NOT_REQUIRED);
        txn.setReversalAttempts(0);
        txn.setCreatedAt(createdAt);
        txn.setUpdatedAt(createdAt.plusSeconds(1));
        return transactionRepository.saveAndFlush(txn);
    }

    @Test
    void returnsGlobalSummaryAndNewestFirstList() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        saveTxn("TXN-1002", "636210000002", PaymentStatus.PENDING, DetailedState.DEBIT_PENDING, "U90", base.plusSeconds(10));
        saveTxn("TXN-1003", "636210000003", PaymentStatus.FAILED, DetailedState.DEBIT_FAILED, "U51", base.plusSeconds(20));
        saveTxn("TXN-1004", "636210000004", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base.plusSeconds(30));

        DashboardTransactionsResponse response = dashboardService.listTransactions(null, null, 50);

        assertThat(response.summary().total()).isEqualTo(4);
        assertThat(response.summary().completed()).isEqualTo(2);
        assertThat(response.summary().pending()).isEqualTo(1);
        assertThat(response.summary().failed()).isEqualTo(1);
        assertThat(response.transactions())
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-1004", "TXN-1003", "TXN-1002", "TXN-1001");
    }

    @Test
    void filtersByStatusWhileKeepingGlobalSummaryCounts() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        saveTxn("TXN-1002", "636210000002", PaymentStatus.PENDING, DetailedState.CREDIT_PENDING, "U90", base.plusSeconds(10));
        saveTxn("TXN-1003", "636210000003", PaymentStatus.FAILED, DetailedState.DEBIT_FAILED, "U51", base.plusSeconds(20));

        DashboardTransactionsResponse response = dashboardService.listTransactions(PaymentStatus.FAILED, null, 50);

        assertThat(response.summary().total()).isEqualTo(3);
        assertThat(response.summary().completed()).isEqualTo(1);
        assertThat(response.summary().pending()).isEqualTo(1);
        assertThat(response.summary().failed()).isEqualTo(1);
        assertThat(response.transactions())
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-1003");
    }

    @Test
    void trimsQueryAndTreatsBlankAsUnfiltered() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        saveTxn("TXN-2002", "636210000002", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base.plusSeconds(10));

        DashboardTransactionsResponse matched = dashboardService.listTransactions(null, "  txn-10  ", 50);
        assertThat(matched.transactions())
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-1001");

        DashboardTransactionsResponse blank = dashboardService.listTransactions(null, "   ", 50);
        assertThat(blank.transactions())
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-2002", "TXN-1001");
    }

    @Test
    void escapesSqlLikeWildcardsInQuery() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-100%", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        saveTxn("TXN-1001", "636210000002", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base.plusSeconds(10));

        DashboardTransactionsResponse percent = dashboardService.listTransactions(null, "%", 50);
        assertThat(percent.transactions())
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-100%");

        DashboardTransactionsResponse underscore = dashboardService.listTransactions(null, "_", 50);
        assertThat(underscore.transactions()).isEmpty();
    }

    @Test
    void clampsLimitToRangeOneToTwoHundred() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        saveTxn("TXN-1002", "636210000002", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base.plusSeconds(10));

        assertThat(dashboardService.listTransactions(null, null, 0).transactions())
                .hasSize(1)
                .extracting(txn -> txn.txnId())
                .containsExactly("TXN-1002");

        assertThat(dashboardService.listTransactions(null, null, -5).transactions())
                .hasSize(1);

        assertThat(dashboardService.listTransactions(null, null, 999).transactions())
                .hasSize(2);
    }

    @Test
    void returnsTransactionDetailWithOrderedHopsAndNullablePreResolveFields() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        PaymentTransaction completed = saveTxn(
                "TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);
        completed.setDebitCbsRefId("DR-1");
        completed.setCreditCbsRefId("CR-1");
        completed.setReversalStatus(ReversalStatus.FAILED);
        completed.setReversalReason("U31: Frozen");
        completed.setReversalAttempts(1);
        completed.setNextReversalRetryAt(base.plusSeconds(30));
        completed.setStatusCheckAttempts(2);
        completed.setNextStatusCheckAt(base.plusSeconds(60));
        transactionRepository.saveAndFlush(completed);

        hopLogRepository.saveAndFlush(new PaymentHopLog(
                "TXN-1001", HopType.VPA_RESOLVE, "beta",
                "http://localhost:8082/v1/psp/vpa/resolve", 200,
                HopOutcome.SUCCESS, "00", 18L, base));
        hopLogRepository.saveAndFlush(new PaymentHopLog(
                "TXN-1001", HopType.CBS_DEBIT, "HDFC",
                "http://localhost:9081/v1/cbs/debit", 200,
                HopOutcome.SUCCESS, "00", 41L, base.plusMillis(20)));

        TransactionDetailDto detail = dashboardService.getTransactionDetail("TXN-1001");

        assertThat(detail.txnId()).isEqualTo("TXN-1001");
        assertThat(detail.payerAccountNumber()).isEqualTo("1000000001");
        assertThat(detail.payeeAccountNumber()).isEqualTo("2000000001");
        assertThat(detail.payeeIfsc()).isEqualTo("ICIC0005678");
        assertThat(detail.payeeName()).isEqualTo("Bob Verma");
        assertThat(detail.amountPaise()).isEqualTo(10_050L);
        assertThat(detail.note()).isEqualTo("Dinner split");
        assertThat(detail.debitCbsRefId()).isEqualTo("DR-1");
        assertThat(detail.creditCbsRefId()).isEqualTo("CR-1");
        assertThat(detail.reversalReason()).isEqualTo("U31: Frozen");
        assertThat(detail.reversalAttempts()).isEqualTo(1);
        assertThat(detail.nextReversalRetryAt()).isEqualTo(base.plusSeconds(30));
        assertThat(detail.statusCheckAttempts()).isEqualTo(2);
        assertThat(detail.nextStatusCheckAt()).isEqualTo(base.plusSeconds(60));
        assertThat(detail.hops())
                .extracting(hop -> hop.hop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT);

        saveTxn("TXN-ROUTE-FAIL", "636210000002", PaymentStatus.FAILED, DetailedState.ROUTING_FAILED, "U16", base);
        TransactionDetailDto preResolve = dashboardService.getTransactionDetail("TXN-ROUTE-FAIL");

        assertThat(preResolve.payeeAccountNumber()).isNull();
        assertThat(preResolve.payeeIfsc()).isNull();
        assertThat(preResolve.payeeName()).isNull();
        assertThat(preResolve.debitCbsRefId()).isNull();
        assertThat(preResolve.creditCbsRefId()).isNull();
        assertThat(preResolve.reversalCbsRefId()).isNull();
        assertThat(preResolve.hops()).isEmpty();
    }

    @Test
    void trimsTxnIdAndThrowsPaymentNotFoundWhenMissing() {
        Instant base = Instant.parse("2026-12-29T10:00:00Z");
        saveTxn("TXN-1001", "636210000001", PaymentStatus.COMPLETED, DetailedState.COMPLETED, "00", base);

        assertThat(dashboardService.getTransactionDetail("  TXN-1001  ").txnId()).isEqualTo("TXN-1001");

        assertThatThrownBy(() -> dashboardService.getTransactionDetail("UNKNOWN"))
                .isInstanceOf(PaymentNotFoundException.class);
        assertThatThrownBy(() -> dashboardService.getTransactionDetail("   "))
                .isInstanceOf(PaymentNotFoundException.class);
    }
}
