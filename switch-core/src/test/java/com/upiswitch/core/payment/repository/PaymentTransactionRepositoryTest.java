package com.upiswitch.core.payment.repository;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;
import com.upiswitch.core.payment.model.PaymentHopLog;
import com.upiswitch.core.payment.model.PaymentTransaction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class PaymentTransactionRepositoryTest {

    @Autowired
    private PaymentTransactionRepository transactionRepository;

    @Autowired
    private PaymentHopLogRepository hopLogRepository;

    private PaymentTransaction newTransaction(String txnId, String rrn) {
        Instant now = Instant.parse("2026-12-28T10:00:00Z");
        PaymentTransaction txn = new PaymentTransaction();
        txn.setTxnId(txnId);
        txn.setRrn(rrn);
        txn.setPayerVpa("alice@alpha");
        txn.setPayerAccountNumber("1000000001");
        txn.setPayerIfsc("HDFC0001234");
        txn.setPayerName("Alice Sharma");
        txn.setPayeeVpa("bob@beta");
        txn.setAmountPaise(10_000L);
        txn.setCurrency("INR");
        txn.setStatus(PaymentStatus.PENDING);
        txn.setDetailedState(DetailedState.INITIATED);
        txn.setReversalStatus(ReversalStatus.NOT_REQUIRED);
        txn.setCreatedAt(now);
        txn.setUpdatedAt(now);
        return txn;
    }

    @Test
    void persistsAndReloadsTransactionAndOrderedHopLogs() {
        PaymentTransaction saved = transactionRepository.saveAndFlush(
                newTransaction("TXN-1001", "636210000001"));

        hopLogRepository.saveAndFlush(new PaymentHopLog(
                "TXN-1001", HopType.VPA_RESOLVE, "beta",
                "http://localhost:8082/v1/psp/vpa/resolve", 200,
                HopOutcome.SUCCESS, "00", 42L, Instant.now()));
        hopLogRepository.saveAndFlush(new PaymentHopLog(
                "TXN-1001", HopType.CBS_DEBIT, "HDFC",
                "http://localhost:9081/v1/cbs/debit", 200,
                HopOutcome.SUCCESS, "00", 55L, Instant.now()));

        PaymentTransaction reloaded = transactionRepository.findById(saved.getTxnId()).orElseThrow();
        assertThat(reloaded.getRrn()).isEqualTo("636210000001");
        assertThat(reloaded.getAmountPaise()).isEqualTo(10_000L);
        assertThat(reloaded.getDetailedState()).isEqualTo(DetailedState.INITIATED);

        List<PaymentHopLog> hops = hopLogRepository.findByTxnIdOrderByIdAsc("TXN-1001");
        assertThat(hops).extracting(hop -> hop.getHop())
                .containsExactly(HopType.VPA_RESOLVE, HopType.CBS_DEBIT);
    }

    @Test
    void enforcesUniqueRrnConstraint() {
        transactionRepository.saveAndFlush(newTransaction("TXN-2001", "636210000099"));

        assertThatThrownBy(() -> transactionRepository.saveAndFlush(
                newTransaction("TXN-2002", "636210000099")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
