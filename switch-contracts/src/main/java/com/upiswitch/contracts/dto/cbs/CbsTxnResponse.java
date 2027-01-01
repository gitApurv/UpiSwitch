package com.upiswitch.contracts.dto.cbs;

import com.upiswitch.contracts.enums.CbsTxnStatus;

import java.time.Instant;

public record CbsTxnResponse(
                String txnId,
                String cbsRefId,
                CbsTxnStatus status,
                String responseCode,
                String responseMessage,
                Instant processedAt) {
}
