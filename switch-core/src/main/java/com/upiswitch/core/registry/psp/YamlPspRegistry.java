package com.upiswitch.core.registry.psp;

import com.upiswitch.contracts.api.PspApi;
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
public class YamlPspRegistry implements PspRegistry {

    private final Map<String, PspEntry> entries;
    private final HttpClientFactory httpClientFactory;
    private final ConcurrentHashMap<String, PspApi> clientCache = new ConcurrentHashMap<>();

    public YamlPspRegistry(SwitchRoutingProperties properties, HttpClientFactory httpClientFactory) {
        this.httpClientFactory = httpClientFactory;
        Map<String, PspEntry> normalized = new HashMap<>();
        properties.psps().forEach((rawHandle, cfg) -> {
            String handle = rawHandle.trim().toLowerCase(Locale.ROOT);
            normalized.put(handle, new PspEntry(
                    handle,
                    cfg.baseUrl(),
                    cfg.effectiveStatus(),
                    cfg.effectiveConnectTimeoutMs(),
                    cfg.effectiveReadTimeoutMs(SwitchRoutingProperties.DEFAULT_PSP_READ_TIMEOUT_MS)));
        });
        this.entries = Map.copyOf(normalized);
    }

    @Override
    public Optional<PspEntry> findActive(String handle) {
        if (handle == null || handle.isBlank()) {
            return Optional.empty();
        }
        PspEntry entry = entries.get(handle.trim().toLowerCase(Locale.ROOT));
        if (entry == null || entry.status() != ParticipantStatus.ACTIVE) {
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    @Override
    public List<PspEntry> findAll() {
        return entries.values().stream()
                .sorted(Comparator.comparing(entry -> entry.handle()))
                .toList();
    }

    @Override
    public PspApi clientFor(PspEntry entry) {
        return clientCache.computeIfAbsent(
                entry.handle(),
                k -> httpClientFactory.createClient(
                        PspApi.class,
                        entry.baseUrl(),
                        entry.connectTimeoutMs(),
                        entry.readTimeoutMs()));
    }
}
