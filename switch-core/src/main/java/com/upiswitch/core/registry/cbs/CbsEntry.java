package com.upiswitch.core.registry.cbs;

import com.upiswitch.contracts.enums.ParticipantStatus;

public record CbsEntry(
                String bankCode,
                String baseUrl,
                ParticipantStatus status,
                int connectTimeoutMs,
                int readTimeoutMs) {
}
