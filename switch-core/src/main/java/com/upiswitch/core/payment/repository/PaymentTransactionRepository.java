package com.upiswitch.core.payment.repository;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.core.payment.model.PaymentTransaction;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, String> {

    List<PaymentTransaction> findTop50ByDetailedStateInAndNextReversalRetryAtLessThanEqualOrderByNextReversalRetryAtAsc(
            Collection<DetailedState> states,
            Instant now);

    @Query("""
            SELECT t FROM PaymentTransaction t
            WHERE t.detailedState IN :states
              AND t.nextStatusCheckAt IS NOT NULL
              AND t.nextStatusCheckAt <= :now
            ORDER BY t.nextStatusCheckAt ASC
            """)
    List<PaymentTransaction> findDueStatusChecks(
            @Param("states") Collection<DetailedState> states,
            @Param("now") Instant now,
            Pageable pageable);

    @Query("""
            SELECT t FROM PaymentTransaction t
            WHERE t.detailedState = :state
              AND t.nextStatusCheckAt IS NOT NULL
              AND t.nextStatusCheckAt <= :now
            ORDER BY t.nextStatusCheckAt ASC
            """)
    List<PaymentTransaction> findExpiredPending(
            @Param("state") DetailedState state,
            @Param("now") Instant now,
            Pageable pageable);

    long countByStatus(PaymentStatus status);

    @Query("""
            SELECT t FROM PaymentTransaction t
            WHERE (:status IS NULL OR t.status = :status)
              AND (:pattern IS NULL OR LOWER(t.txnId) LIKE :pattern ESCAPE '\\')
            ORDER BY t.createdAt DESC, t.txnId DESC
            """)
    List<PaymentTransaction> searchDashboardTransactions(
            @Param("status") PaymentStatus status,
            @Param("pattern") String pattern,
            Pageable pageable);
}
