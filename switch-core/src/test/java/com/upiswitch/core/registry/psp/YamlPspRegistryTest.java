package com.upiswitch.core.registry.psp;

import com.upiswitch.contracts.api.PspApi;
import com.upiswitch.contracts.enums.ParticipantStatus;
import com.upiswitch.core.config.SwitchRoutingProperties;
import com.upiswitch.core.registry.http.HttpClientFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class YamlPspRegistryTest {

    private YamlPspRegistry registry;

    @BeforeEach
    void setUp() {
        SwitchRoutingProperties props = new SwitchRoutingProperties(
                Map.of(
                        "Alpha", new SwitchRoutingProperties.ParticipantConfig(
                                "http://localhost:8081", ParticipantStatus.ACTIVE, null, null),
                        "paused", new SwitchRoutingProperties.ParticipantConfig(
                                "http://localhost:8089", ParticipantStatus.SUSPENDED, 1000, 1500)
                ),
                Map.of()
        );
        registry = new YamlPspRegistry(props, new HttpClientFactory());
    }

    @Test
    void findsActiveHandleCaseInsensitivelyWithDefaultTimeouts() {
        PspEntry entry = registry.findActive("ALPHA").orElseThrow();

        assertThat(entry.handle()).isEqualTo("alpha");
        assertThat(entry.baseUrl()).isEqualTo("http://localhost:8081");
        assertThat(entry.status()).isEqualTo(ParticipantStatus.ACTIVE);
        assertThat(entry.connectTimeoutMs()).isEqualTo(2000);
        assertThat(entry.readTimeoutMs()).isEqualTo(3000);
    }

    @Test
    void returnsEmptyForUnknownOrSuspendedOrBlankHandle() {
        assertThat(registry.findActive("unknown")).isEmpty();
        assertThat(registry.findActive("paused")).isEmpty();
        assertThat(registry.findActive("   ")).isEmpty();
        assertThat(registry.findActive(null)).isEmpty();
    }

    @Test
    void cachesClientProxyPerHandle() {
        PspEntry entry = registry.findActive("alpha").orElseThrow();
        PspApi first = registry.clientFor(entry);
        PspApi second = registry.clientFor(entry);

        assertThat(first).isNotNull().isSameAs(second);
    }

    @Test
    void listsAllConfiguredHandlesSortedIncludingSuspended() {
        assertThat(registry.findAll())
                .extracting(entry -> entry.handle(), entry -> entry.status())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("alpha", ParticipantStatus.ACTIVE),
                        org.assertj.core.groups.Tuple.tuple("paused", ParticipantStatus.SUSPENDED));
    }
}
