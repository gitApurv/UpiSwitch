package com.upiswitch.core.registry.cbs;

import com.upiswitch.contracts.api.CbsApi;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.core.config.SwitchRoutingProperties;
import com.upiswitch.core.registry.http.HttpClientFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class YamlCbsRegistryTest {

    private YamlCbsRegistry registry;

    @BeforeEach
    void setUp() {
        SwitchRoutingProperties props = new SwitchRoutingProperties(
                Map.of(),
                Map.of(
                        "hdfc", new SwitchRoutingProperties.ParticipantConfig(
                                "http://localhost:9081", null, null, null),
                        "SBIN", new SwitchRoutingProperties.ParticipantConfig(
                                "http://localhost:9089", ParticipantStatus.SUSPENDED, 1000, 4000)
                )
        );
        registry = new YamlCbsRegistry(props, new HttpClientFactory());
    }

    @Test
    void findsActiveBankCodeCaseInsensitivelyWithDefaults() {
        CbsEntry entry = registry.findActive("hdfc").orElseThrow();

        assertThat(entry.bankCode()).isEqualTo("HDFC");
        assertThat(entry.baseUrl()).isEqualTo("http://localhost:9081");
        assertThat(entry.status()).isEqualTo(ParticipantStatus.ACTIVE);
        assertThat(entry.connectTimeoutMs()).isEqualTo(2000);
        assertThat(entry.readTimeoutMs()).isEqualTo(5000);
    }

    @Test
    void returnsEmptyForUnknownOrSuspendedOrBlankBankCode() {
        assertThat(registry.findActive("AXIS")).isEmpty();
        assertThat(registry.findActive("SBIN")).isEmpty();
        assertThat(registry.findActive("")).isEmpty();
        assertThat(registry.findActive(null)).isEmpty();
    }

    @Test
    void cachesClientProxyPerBankCode() {
        CbsEntry entry = registry.findActive("HDFC").orElseThrow();
        CbsApi first = registry.clientFor(entry);
        CbsApi second = registry.clientFor(entry);

        assertThat(first).isNotNull().isSameAs(second);
    }

    @Test
    void listsAllConfiguredBanksSortedIncludingSuspended() {
        assertThat(registry.findAll())
                .extracting(entry -> entry.bankCode(), entry -> entry.status())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("HDFC", ParticipantStatus.ACTIVE),
                        org.assertj.core.groups.Tuple.tuple("SBIN", ParticipantStatus.SUSPENDED));
    }
}
