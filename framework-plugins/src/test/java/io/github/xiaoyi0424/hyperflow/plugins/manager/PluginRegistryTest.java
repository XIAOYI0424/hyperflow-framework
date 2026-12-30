package io.github.xiaoyi0424.hyperflow.plugins.manager;

import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 插件市场注册中心：许可白名单与 SPI 契约版本兼容性测试。 */
class PluginRegistryTest {

    private static Plugin plugin(String name) {
        return new Plugin() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String version() {
                return "1.0.0";
            }
        };
    }

    @Test
    void registersPluginWithAllowedLicenseAndSatisfiedSpis() {
        PluginRegistry registry = new PluginRegistry(new PluginManager(), Set.of("spi.plugin:1", "spi.mcp:1"));
        PluginDescriptor descriptor = PluginDescriptor.of("plugin-ai-mcp", "2.0.0", "Apache-2.0",
                Set.of("spi.mcp.tool:1"), Set.of("spi.plugin:1", "spi.mcp:1"));
        registry.register(plugin("plugin-ai-mcp"), Map.of("mode", "strict"), descriptor);
        assertEquals("INITIALIZED", registry.state("plugin-ai-mcp"));
        assertEquals(descriptor, registry.descriptor("plugin-ai-mcp"));
        assertEquals(1, registry.descriptors().size());
    }

    @Test
    void rejectsForbiddenLicenseNameMismatchAndIncompatibleSpi() {
        PluginRegistry registry = new PluginRegistry(new PluginManager(), Set.of("spi.plugin:1"));

        assertThrows(IllegalArgumentException.class, () -> PluginDescriptor.of("p", "1.0.0", "AGPL-3.0",
                Set.of(), Set.of()), "禁止传染性许可");
        assertThrows(IllegalArgumentException.class, () -> PluginDescriptor.of("p", "1.0", "MIT",
                Set.of(), Set.of()), "版本必须为语义化版本");
        assertFalse(PluginDescriptor.isLicenseAllowed("BSL-1.1"));

        assertThrows(IllegalArgumentException.class, () -> registry.register(plugin("a"), Map.of(),
                PluginDescriptor.of("b", "1.0.0", "MIT", Set.of(), Set.of())));
        assertThrows(IllegalArgumentException.class, () -> registry.register(plugin("a"), Map.of(),
                PluginDescriptor.of("a", "1.0.0", "MIT", Set.of(), Set.of("spi.unknown:1"))));
        assertThrows(IllegalArgumentException.class, () -> registry.register(plugin("a"), Map.of(),
                PluginDescriptor.of("a", "1.0.0", "MIT", Set.of(), Set.of("spi.plugin:2"))));
        assertEquals(0, registry.descriptors().size(), "校验失败不得留下半注册状态");
    }
}
