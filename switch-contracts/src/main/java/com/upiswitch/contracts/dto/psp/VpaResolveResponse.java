package com.upiswitch.contracts.dto.psp;

import com.upiswitch.contracts.enums.VpaStatus;

public record VpaResolveResponse(
                String txnId,
                String vpa,
                VpaStatus status,
                String accountNumber,
                String ifsc,
                String holderName,
                String responseCode,
                String responseMessage) {
}
