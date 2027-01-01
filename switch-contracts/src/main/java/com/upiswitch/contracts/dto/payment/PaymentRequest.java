package com.upiswitch.contracts.dto.payment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public record PaymentRequest(
        @NotBlank @Size(max = 64) String txnId,

        @Valid @NotNull PayerDetails payer,

        @NotBlank @Pattern(regexp = VPA_REGEX, message = "must be a valid VPA") String payeeVpa,

        @NotNull @Min(1) Long amountPaise,

        @NotBlank @Pattern(regexp = "^INR$", message = "only INR currency is supported") String currency,

        @Size(max = 100) String note,

        @NotNull Instant timestamp) {
    public static final String VPA_REGEX = "^[a-zA-Z0-9._-]{2,256}@[a-zA-Z0-9.-]{2,64}$";
    public static final String IFSC_REGEX = "^[A-Za-z]{4}0[A-Za-z0-9]{6}$";
}
