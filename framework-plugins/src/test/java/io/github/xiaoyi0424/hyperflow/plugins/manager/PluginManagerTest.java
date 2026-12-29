package io.github.xiaoyi0424.hyperflow.plugins.manager;

import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;
import io.github.xiaoyi0424.hyperflow.spi.plugin.PluginContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PluginManagerTest {

    @Test
    void pluginsShareLifecycleAndIsolatedConfig() {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        Plugin builtin = new Plugin() {
            @Override
            public String name() {
                return "plugin-auth";
            }

            @Override
            public String version() {
                return "1.0";
            }

            @Override
            public void start() {
                starts.incrementAndGet();
            }

            @Override
            public void stop() {
                stops.incrementAndGet();
            }
        };
        Plugin thirdParty = new Plugin() {
            @Override
            public String name() {
                return "third-party";
            }

            @Override
            public String version() {
                return "2.0";
            }
        };

        PluginManager manager = new PluginManager();
        manager.register(builtin, Map.of("k", "v1"));
        manager.register(thirdParty, Map.of("k", "v2"));
        assertEquals("INITIALIZED", manager.state("plugin-auth"));
        assertEquals("v1", manager.context("plugin-auth").configValue("k", ""));
        assertEquals("v2", manager.context("third-party").configValue("k", ""));
        assertEquals("default", manager.context("third-party").configValue("missing", "default"));

        manager.startAll();
        assertEquals(1, starts.get(), "仅带 start 实现的插件计数");
        assertEquals("STARTED", manager.state("third-party"));
        manager.stopAll();
        assertEquals(1, stops.get());
        assertEquals(List.of("plugin-auth", "third-party"), manager.names());
    }

    @Test
    void duplicatePluginRejected() {
        PluginManager manager = new PluginManager();
        Plugin p = new Plugin() {
            @Override
            public String name() {
                return "dup";
            }

            @Override
            public String version() {
                return "1.0";
            }
        };
        manager.register(p, Map.of());
        assertThrows(IllegalArgumentException.class, () -> manager.register(p, Map.of()));
    }
}
