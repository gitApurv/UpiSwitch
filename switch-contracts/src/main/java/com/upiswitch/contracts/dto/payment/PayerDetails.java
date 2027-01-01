package com.upiswitch.contracts.dto.payment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PayerDetails(
                @NotBlank @Pattern(regexp = PaymentRequest.VPA_REGEX, message = "must be a valid VPA") String vpa,

                @NotBlank @Size(max = 64) String accountNumber,

                @NotBlank @Pattern(regexp = PaymentRequest.IFSC_REGEX, message = "must be a valid 11-character IFSC") String ifsc,

                @NotBlank @Size(max = 128) String name) {
}
