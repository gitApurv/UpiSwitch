package com.upiswitch.contracts.dto.payment;

import com.upiswitch.contracts.enums.DetailedState;
import com.upiswitch.contracts.enums.PaymentStatus;
import com.upiswitch.contracts.enums.ReversalStatus;

import java.time.Instant;

public record PaymentResponse(
                String txnId,
                String rrn,
                PaymentStatus status,
                DetailedState detailedState,
                String responseCode,
                String responseMessage,
                String payeeName,
                String debitCbsRefId,
                String creditCbsRefId,
                String reversalCbsRefId,
                ReversalStatus reversalStatus,
                long amountPaise,
                String currency,
                Instant createdAt,
                Instant updatedAt) {
}
