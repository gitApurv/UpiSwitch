package com.upiswitch.core.registry.psp;

import com.upiswitch.contracts.enums.ParticipantStatus;

public record PspEntry(
                String handle,
                String baseUrl,
                ParticipantStatus status,
                int connectTimeoutMs,
                int readTimeoutMs) {
}
