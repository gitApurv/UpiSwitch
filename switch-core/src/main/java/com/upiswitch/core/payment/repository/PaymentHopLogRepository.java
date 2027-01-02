package com.upiswitch.core.payment.repository;

import com.upiswitch.core.payment.model.PaymentHopLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PaymentHopLogRepository extends JpaRepository<PaymentHopLog, Long> {

    List<PaymentHopLog> findByTxnIdOrderByIdAsc(String txnId);
}
