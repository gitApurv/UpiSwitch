package com.upiswitch.core.dashboard.dto;

import com.upiswitch.contracts.enums.ParticipantStatus;

public record CbsParticipantDto(
        String bankCode,
        String baseUrl,
        ParticipantStatus status,
        int connectTimeoutMs,
        int readTimeoutMs) {
}
