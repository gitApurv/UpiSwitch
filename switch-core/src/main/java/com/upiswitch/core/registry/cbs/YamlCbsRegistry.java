package com.upiswitch.core.registry.cbs;

import com.upiswitch.contracts.api.CbsApi;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.core.config.SwitchRoutingProperties;
import com.upiswitch.core.registry.http.HttpClientFactory;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class YamlCbsRegistry implements CbsRegistry {

    private final Map<String, CbsEntry> entries;
    private final HttpClientFactory httpClientFactory;
    private final ConcurrentHashMap<String, CbsApi> clientCache = new ConcurrentHashMap<>();

    public YamlCbsRegistry(SwitchRoutingProperties properties, HttpClientFactory httpClientFactory) {
        this.httpClientFactory = httpClientFactory;
        Map<String, CbsEntry> normalized = new HashMap<>();
        properties.banks().forEach((rawCode, cfg) -> {
            String code = rawCode.trim().toUpperCase(Locale.ROOT);
            normalized.put(code, new CbsEntry(
                    code,
                    cfg.baseUrl(),
                    cfg.effectiveStatus(),
                    cfg.effectiveConnectTimeoutMs(),
                    cfg.effectiveReadTimeoutMs(SwitchRoutingProperties.DEFAULT_CBS_READ_TIMEOUT_MS)));
        });
        this.entries = Map.copyOf(normalized);
    }

    @Override
    public Optional<CbsEntry> findActive(String bankCode) {
        if (bankCode == null || bankCode.isBlank()) {
            return Optional.empty();
        }
        CbsEntry entry = entries.get(bankCode.trim().toUpperCase(Locale.ROOT));
        if (entry == null || entry.status() != ParticipantStatus.ACTIVE) {
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    @Override
    public List<CbsEntry> findAll() {
        return entries.values().stream()
                .sorted(Comparator.comparing(entry -> entry.bankCode()))
                .toList();
    }

    @Override
    public CbsApi clientFor(CbsEntry entry) {
        return clientCache.computeIfAbsent(
                entry.bankCode(),
                k -> httpClientFactory.createClient(
                        CbsApi.class,
                        entry.baseUrl(),
                        entry.connectTimeoutMs(),
                        entry.readTimeoutMs()));
    }
}
