package com.upiswitch.core.config;

import com.upiswitch.contracts.enums.ParticipantStatus;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

@ConfigurationProperties(prefix = "switch.routing")
public record SwitchRoutingProperties(
        Map<String, ParticipantConfig> psps,
        Map<String, ParticipantConfig> banks) {
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 2000;
    public static final int DEFAULT_PSP_READ_TIMEOUT_MS = 3000;
    public static final int DEFAULT_CBS_READ_TIMEOUT_MS = 5000;

    public SwitchRoutingProperties {
        psps = psps == null ? Map.of() : Map.copyOf(psps);
        banks = banks == null ? Map.of() : Map.copyOf(banks);
    }

    public record ParticipantConfig(
            String baseUrl,
            ParticipantStatus status,
            Integer connectTimeoutMs,
            Integer readTimeoutMs) {
        public ParticipantStatus effectiveStatus() {
            return status == null ? ParticipantStatus.ACTIVE : status;
        }

        public int effectiveConnectTimeoutMs() {
            return connectTimeoutMs == null ? DEFAULT_CONNECT_TIMEOUT_MS : connectTimeoutMs;
        }

        public int effectiveReadTimeoutMs(int defaultReadTimeoutMs) {
            return readTimeoutMs == null ? defaultReadTimeoutMs : readTimeoutMs;
        }
    }
}
