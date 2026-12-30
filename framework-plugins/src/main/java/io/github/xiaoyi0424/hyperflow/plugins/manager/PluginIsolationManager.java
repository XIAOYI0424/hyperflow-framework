package io.github.xiaoyi0424.hyperflow.plugins.manager;

import java.io.IOException;
import java.net.URL;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 插件隔离管理器：为每个插件维护独立的 {@link IsolatedPluginClassLoader}，
 * 统一创建与关闭，避免跨插件类污染与类加载器泄漏。
 */
public final class PluginIsolationManager {
    private final PluginQuota quota;
    private final ClassLoader parent;
    private final Map<String, IsolatedPluginClassLoader> loaders = new ConcurrentHashMap<>();

    public PluginIsolationManager() {
        this(PluginQuota.defaults(), PluginIsolationManager.class.getClassLoader());
    }

    public PluginIsolationManager(PluginQuota quota, ClassLoader parent) {
        this.quota = Objects.requireNonNull(quota, "quota");
        this.parent = Objects.requireNonNull(parent, "parent");
    }

    public IsolatedPluginClassLoader create(String pluginName, URL[] classpath) {
        IsolatedPluginClassLoader loader = new IsolatedPluginClassLoader(
                pluginName, classpath, parent, quota.maxLoadedClassesPerPlugin());
        if (loaders.putIfAbsent(pluginName, loader) != null) {
            throw new IllegalArgumentException("Duplicate isolated loader: " + pluginName);
        }
        return loader;
    }

    public IsolatedPluginClassLoader loader(String pluginName) {
        return loaders.get(pluginName);
    }

    public void close(String pluginName) throws IOException {
        IsolatedPluginClassLoader loader = loaders.remove(pluginName);
        if (loader != null) {
            loader.close();
        }
    }

    public int activeCount() {
        return loaders.size();
    }
}
