package io.github.xiaoyi0424.hyperflow.plugins.manager;

/**
 * 插件资源配额：限制插件数量、隔离配置大小与单插件可加载类数量，防止插件耗尽宿主资源。
 */
public record PluginQuota(int maxPlugins, long maxConfigBytes, int maxLoadedClassesPerPlugin) {

    public PluginQuota {
        if (maxPlugins < 1 || maxConfigBytes < 1 || maxLoadedClassesPerPlugin < 1) {
            throw new IllegalArgumentException("Plugin quota values must be positive");
        }
    }

    public static PluginQuota defaults() {
        return new PluginQuota(64, 64 * 1024, 4096);
    }

    public void checkConfig(String configJson) {
        if (configJson != null && configJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxConfigBytes) {
            throw new IllegalArgumentException("Plugin config exceeds quota: " + maxConfigBytes + " bytes");
        }
    }
}
