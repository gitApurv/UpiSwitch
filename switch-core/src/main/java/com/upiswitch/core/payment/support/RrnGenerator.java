package com.upiswitch.core.payment.support;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class RrnGenerator {

    private static final long SEQUENCE_MOD = 100_000_000L;

    private final AtomicLong counter = new AtomicLong(
            ThreadLocalRandom.current().nextLong(SEQUENCE_MOD));

    public String nextRrn() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        int yearDigit = today.getYear() % 10;
        int dayOfYear = today.getDayOfYear();
        long seq = Math.floorMod(counter.incrementAndGet(), SEQUENCE_MOD);
        return String.format("%d%03d%08d", yearDigit, dayOfYear, seq);
    }
}
