package com.upiswitch.mockcbs.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "mock.cbs")
public record MockCbsProperties(
        String bankCode,
        List<AccountSeed> accounts) {

    public MockCbsProperties {
        accounts = accounts == null ? List.of() : List.copyOf(accounts);
    }

    public record AccountSeed(
            String accountNumber,
            String ifsc,
            String holderName,
            long balancePaise,
            boolean frozen,
            long debitDelayMs,
            long creditDelayMs,
            boolean failReversal) {
    }
}
