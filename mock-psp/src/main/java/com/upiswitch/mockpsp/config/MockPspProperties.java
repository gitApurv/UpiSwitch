package com.upiswitch.mockpsp.config;

import com.upiswitch.contracts.enums.VpaStatus;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@ConfigurationProperties(prefix = "mock.psp")
public class MockPspProperties {

    private final String handle;
    private final List<VpaEntry> vpas;
    private final Map<String, VpaEntry> vpasByNormalizedAddress;

    public MockPspProperties(String handle, List<VpaEntry> vpas) {
        this.handle = handle;
        this.vpas = vpas == null ? List.of() : List.copyOf(vpas);
        this.vpasByNormalizedAddress = this.vpas.stream()
                .collect(Collectors.toUnmodifiableMap(
                        entry -> normalize(entry.vpa()),
                        Function.identity(),
                        (first, ignored) -> first));
    }

    public String getHandle() {
        return handle;
    }

    public List<VpaEntry> getVpas() {
        return vpas;
    }

    public Optional<VpaEntry> findByVpa(String vpa) {
        if (vpa == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(vpasByNormalizedAddress.get(normalize(vpa)));
    }

    public static String normalize(String vpa) {
        return vpa.trim().toLowerCase(Locale.ROOT);
    }

    public record VpaEntry(
            String vpa,
            VpaStatus status,
            String accountNumber,
            String ifsc,
            String holderName) {
    }
}
