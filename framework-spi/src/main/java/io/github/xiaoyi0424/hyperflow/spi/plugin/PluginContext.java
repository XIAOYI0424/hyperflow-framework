package io.github.xiaoyi0424.hyperflow.spi.plugin;

import java.util.Map;

/** 插件上下文：提供隔离的配置视图与共享的服务注册入口。 */
public record PluginContext(String pluginName, Map<String, String> config) {
    public PluginContext {
        config = config == null ? Map.of() : Map.copyOf(config);
    }

    public String configValue(String key, String defaultValue) {
        return config.getOrDefault(key, defaultValue);
    }
}
