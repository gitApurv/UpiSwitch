package com.upiswitch.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "switch.status-check")
public record StatusCheckProperties(
        Boolean enabled,
        Long intervalMs,
        Long initialDelayMs,
        Integer maxAttempts,
        Long notFoundGraceMs,
        Integer notFoundMinAttempts,
        Long preCallLeaseBufferMs) {

    public static final boolean DEFAULT_ENABLED = true;
    public static final long DEFAULT_INTERVAL_MS = 30_000L;
    public static final long DEFAULT_INITIAL_DELAY_MS = 30_000L;
    public static final int DEFAULT_MAX_ATTEMPTS = 5;
    public static final long DEFAULT_NOT_FOUND_GRACE_MS = 30_000L;
    public static final int DEFAULT_NOT_FOUND_MIN_ATTEMPTS = 2;
    public static final long DEFAULT_PRE_CALL_LEASE_BUFFER_MS = 10_000L;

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

    public long effectiveNotFoundGraceMs() {
        return notFoundGraceMs == null ? DEFAULT_NOT_FOUND_GRACE_MS : notFoundGraceMs;
    }

    public int effectiveNotFoundMinAttempts() {
        return notFoundMinAttempts == null ? DEFAULT_NOT_FOUND_MIN_ATTEMPTS : notFoundMinAttempts;
    }

    public long effectivePreCallLeaseBufferMs() {
        return preCallLeaseBufferMs == null ? DEFAULT_PRE_CALL_LEASE_BUFFER_MS : preCallLeaseBufferMs;
    }

    public long backoffDelayMs(int completedAttempts) {
        int shift = Math.max(0, Math.min(completedAttempts - 1, 5));
        return effectiveInitialDelayMs() * (1L << shift);
    }
}
