package com.upiswitch.core.payment.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "switch.reversal-retry", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ReversalRetryScheduler {

    private final ReversalRetryService retryService;

    @Scheduled(fixedDelayString = "${switch.reversal-retry.interval-ms:30000}")
    public void run() {
        int processed = retryService.retryDueReversals();
        if (processed > 0) {
            log.info("Reversal retry sweep processed {} transaction(s)", processed);
        }
    }
}
