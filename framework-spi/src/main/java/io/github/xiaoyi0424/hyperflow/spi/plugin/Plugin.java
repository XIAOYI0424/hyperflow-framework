package io.github.xiaoyi0424.hyperflow.spi.plugin;

/**
 * 插件 SPI：三方与内置插件实现同一接口，平权扩展。
 * 生命周期：init → start → stop，由 PluginManager 统一调度与隔离配置。
 */
public interface Plugin {
    String name();

    String version();

    default void init(PluginContext context) {
    }

    default void start() {
    }

    default void stop() {
    }
}
