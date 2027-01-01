package com.upiswitch.contracts.dto.cbs;

import com.upiswitch.contracts.enums.CbsTxnOperation;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CbsTxnStatusRequest(
        @NotBlank String txnId,
        @NotBlank String rrn,
        @NotNull CbsTxnOperation operation) {
}
