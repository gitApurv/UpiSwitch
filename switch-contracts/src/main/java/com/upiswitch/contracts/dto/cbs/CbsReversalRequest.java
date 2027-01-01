package com.upiswitch.contracts.dto.cbs;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;

public record CbsReversalRequest(
                @NotBlank String txnId,
                @NotBlank String rrn,
                @NotBlank String originalDebitCbsRefId,
                @NotBlank String accountNumber,
                @NotBlank String ifsc,
                @Min(1) long amountPaise,
                @NotBlank String currency,
                @NotBlank String reason,
                @NotNull Instant timestamp) {
}
