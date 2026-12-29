package io.github.xiaoyi0424.hyperflow.plugins.manager;

import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;
import io.github.xiaoyi0424.hyperflow.spi.plugin.PluginContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 插件生命周期管理器：内置与三方插件实现同一 Plugin SPI，平权注册；
 * 每个插件获得隔离的配置视图，统一 init → start → stop 调度。
 */
public final class PluginManager {
    private final Map<String, Plugin> plugins = new LinkedHashMap<>();
    private final Map<String, PluginContext> contexts = new LinkedHashMap<>();
    private final Map<String, String> state = new LinkedHashMap<>();

    public void register(Plugin plugin, Map<String, String> config) {
        if (plugins.containsKey(plugin.name())) {
            throw new IllegalArgumentException("Duplicate plugin: " + plugin.name());
        }
        PluginContext ctx = new PluginContext(plugin.name(), config);
        plugins.put(plugin.name(), plugin);
        contexts.put(plugin.name(), ctx);
        state.put(plugin.name(), "REGISTERED");
        plugin.init(ctx);
        state.put(plugin.name(), "INITIALIZED");
    }

    public void startAll() {
        for (Plugin plugin : plugins.values()) {
            plugin.start();
            state.put(plugin.name(), "STARTED");
        }
    }

    public void stopAll() {
        for (Plugin plugin : plugins.values()) {
            plugin.stop();
            state.put(plugin.name(), "STOPPED");
        }
    }

    public String state(String name) {
        return state.get(name);
    }

    public List<String> names() {
        return new ArrayList<>(plugins.keySet());
    }

    public PluginContext context(String name) {
        return contexts.get(name);
    }
}
