package com.upiswitch.core.dashboard.dto;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;

import java.time.Instant;

public record TransactionSummaryDto(
        String txnId,
        String rrn,
        String payerVpa,
        String payeeVpa,
        long amountPaise,
        String currency,
        PaymentStatus status,
        DetailedState detailedState,
        String responseCode,
        ReversalStatus reversalStatus,
        Instant createdAt,
        Instant updatedAt) {
}
