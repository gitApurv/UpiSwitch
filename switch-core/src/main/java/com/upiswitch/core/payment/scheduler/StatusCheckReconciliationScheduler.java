package com.upiswitch.core.payment.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "switch.status-check", name = "enabled", havingValue = "true", matchIfMissing = true)
public class StatusCheckReconciliationScheduler {

    private final StatusCheckReconciliationService reconciliationService;

    @Scheduled(fixedDelayString = "${switch.status-check.interval-ms:30000}")
    public void run() {
        int processed = reconciliationService.reconcileDueTransactions();
        if (processed > 0) {
            log.info("Status-check reconciliation sweep processed {} transaction(s)", processed);
        }
    }
}
