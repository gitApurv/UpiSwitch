package com.upiswitch.core.dashboard.dto;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;

import java.time.Instant;
import java.util.List;

public record TransactionDetailDto(
        String txnId,
        String rrn,
        String payerVpa,
        String payerAccountNumber,
        String payerIfsc,
        String payerName,
        String payeeVpa,
        String payeeAccountNumber,
        String payeeIfsc,
        String payeeName,
        long amountPaise,
        String currency,
        String note,
        PaymentStatus status,
        DetailedState detailedState,
        String responseCode,
        String responseMessage,
        String debitCbsRefId,
        String creditCbsRefId,
        String reversalCbsRefId,
        ReversalStatus reversalStatus,
        String reversalReason,
        int reversalAttempts,
        Instant nextReversalRetryAt,
        int statusCheckAttempts,
        Instant nextStatusCheckAt,
        Instant createdAt,
        Instant updatedAt,
        long version,
        List<HopLogDto> hops) {
}
