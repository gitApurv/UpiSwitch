package com.upiswitch.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "switch.reversal-retry")
public record ReversalRetryProperties(
        Boolean enabled,
        Long intervalMs,
        Long initialDelayMs,
        Integer maxAttempts) {
    public static final boolean DEFAULT_ENABLED = true;
    public static final long DEFAULT_INTERVAL_MS = 30_000L;
    public static final long DEFAULT_INITIAL_DELAY_MS = 30_000L;
    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    public boolean isEnabled() {
        return enabled == null ? DEFAULT_ENABLED : enabled;
    }

    public long effectiveIntervalMs() {
        return intervalMs == null ? DEFAULT_INTERVAL_MS : intervalMs;
    }

    public long effectiveInitialDelayMs() {
        return initialDelayMs == null ? DEFAULT_INITIAL_DELAY_MS : initialDelayMs;
    }

    public int effectiveMaxAttempts() {
        return maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
    }

    public long backoffDelayMs(int completedAttempts) {
        int shift = Math.max(0, Math.min(completedAttempts - 1, 5));
        return effectiveInitialDelayMs() * (1L << shift);
    }
}
