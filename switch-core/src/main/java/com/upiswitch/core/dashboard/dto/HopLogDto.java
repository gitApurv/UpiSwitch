package com.upiswitch.core.dashboard.dto;

import com.upiswitch.contracts.enums.HopOutcome;
import com.upiswitch.contracts.enums.HopType;

import java.time.Instant;

public record HopLogDto(
        Long id,
        HopType hop,
        String targetParticipant,
        String targetUrl,
        Integer httpStatus,
        HopOutcome outcome,
        String responseCode,
        long latencyMs,
        Instant createdAt) {
}
