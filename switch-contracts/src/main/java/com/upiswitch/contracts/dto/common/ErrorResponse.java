package com.upiswitch.contracts.dto.common;

import java.time.Instant;

public record ErrorResponse(
                String txnId,
                String responseCode,
                String responseMessage,
                Instant timestamp) {
}
