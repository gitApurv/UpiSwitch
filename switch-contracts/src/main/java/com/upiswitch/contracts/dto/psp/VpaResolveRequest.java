package com.upiswitch.contracts.dto.psp;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record VpaResolveRequest(
                @NotBlank @Size(max = 64) String txnId,

                @NotBlank String vpa) {
}
