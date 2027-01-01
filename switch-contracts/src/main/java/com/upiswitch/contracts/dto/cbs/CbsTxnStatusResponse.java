package com.upiswitch.contracts.dto.cbs;

import com.upiswitch.contracts.enums.CbsTxnOperation;
import com.upiswitch.contracts.enums.CbsTxnQueryStatus;

import java.time.Instant;

public record CbsTxnStatusResponse(
        String txnId,
        CbsTxnOperation operation,
        CbsTxnQueryStatus status,
        String cbsRefId,
        String responseCode,
        String responseMessage,
        Instant processedAt) {
}
