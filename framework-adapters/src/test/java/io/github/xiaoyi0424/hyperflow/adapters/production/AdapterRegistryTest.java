package io.github.xiaoyi0424.hyperflow.adapters.production;

import io.github.xiaoyi0424.hyperflow.spi.adapter.ExternalAdapterDescriptor;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 生产适配器注册表：许可白名单、端口覆盖与健康探针测试。 */
class AdapterRegistryTest {

    private static void registerAll(AdapterRegistry registry, boolean healthyFlag) {
        int i = 0;
        for (String port : AdapterRegistry.REQUIRED_PORTS) {
            registry.register(ExternalAdapterDescriptor.forPort(
                    "adapter-" + (i++), port, "impl", "Apache-2.0"), () -> healthyFlag);
        }
    }

    @Test
    void strictCoverageAndProbesGovernReadiness() {
        AdapterRegistry registry = new AdapterRegistry();
        assertFalse(registry.allHealthy(), "未覆盖端口时不得就绪");
        assertFalse(((Set<?>) registry.healthSnapshot().get("missingPorts")).isEmpty());

        registerAll(registry, true);
        assertTrue(registry.allHealthy());
        assertTrue(registry.forPort("RecordStorePort").isPresent());
        assertFalse(registry.forPort("UnknownPort").isPresent());
        assertTrue(((Set<?>) registry.healthSnapshot().get("missingPorts")).isEmpty());
    }

    @Test
    void unhealthyProbeOrForbiddenLicenseFailsClosed() {
        AdapterRegistry registry = new AdapterRegistry();
        registerAll(registry, false);
        assertFalse(registry.allHealthy(), "任一探针不健康即不可就绪");

        assertThrows(IllegalArgumentException.class, () -> ExternalAdapterDescriptor.forPort(
                "agpl", "RecordStorePort", "impl", "AGPL-3.0"));
        assertFalse(ExternalAdapterDescriptor.isLicenseAllowed("BSL-1.1"));

        AdapterRegistry small = new AdapterRegistry(Set.of("CachePort"), true);
        ExternalAdapterDescriptor cache = ExternalAdapterDescriptor.forPort(
                "redis", "CachePort", "Redis", "BSD-3-Clause", "hotspot-replication");
        small.register(cache, () -> true);
        assertThrows(IllegalArgumentException.class, () -> small.register(cache, () -> true));
        assertThrows(IllegalArgumentException.class, () -> small.register(
                ExternalAdapterDescriptor.forPort("other", "UnknownPort", "impl", "MIT"),
                () -> true));
    }
}
