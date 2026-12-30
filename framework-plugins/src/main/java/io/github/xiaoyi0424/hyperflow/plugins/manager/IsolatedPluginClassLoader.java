package io.github.xiaoyi0424.hyperflow.plugins.manager;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 插件隔离类加载器：JDK / Domain / SPI / Metadata 契约类一律父优先，
 * 保证插件与宿主共享同一 SPI 类型身份；插件自有类按 URL 隔离加载并受配额约束。
 */
public final class IsolatedPluginClassLoader extends URLClassLoader {
    private static final Set<String> PARENT_FIRST_PREFIXES = Set.of(
            "java.", "javax.", "jdk.", "sun.",
            "io.github.xiaoyi0424.hyperflow.domain.",
            "io.github.xiaoyi0424.hyperflow.spi.",
            "io.github.xiaoyi0424.hyperflow.metadata.");

    private final String pluginName;
    private final int maxLoadedClasses;
    private final AtomicInteger loaded = new AtomicInteger();

    public IsolatedPluginClassLoader(String pluginName, URL[] urls, ClassLoader parent, int maxLoadedClasses) {
        super(urls, Objects.requireNonNull(parent, "parent"));
        this.pluginName = Objects.requireNonNull(pluginName, "pluginName");
        if (maxLoadedClasses < 1) {
            throw new IllegalArgumentException("maxLoadedClasses must be positive");
        }
        this.maxLoadedClasses = maxLoadedClasses;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> loadedClass = findLoadedClass(name);
            if (loadedClass == null) {
                if (isParentFirst(name)) {
                    loadedClass = getParent().loadClass(name);
                } else {
                    if (loaded.incrementAndGet() > maxLoadedClasses) {
                        throw new ClassNotFoundException(
                                "Plugin class quota exceeded: " + pluginName + " (" + maxLoadedClasses + ")");
                    }
                    try {
                        loadedClass = findClass(name);
                    } catch (ClassNotFoundException e) {
                        loadedClass = getParent().loadClass(name);
                    }
                }
            }
            if (resolve) {
                resolveClass(loadedClass);
            }
            return loadedClass;
        }
    }

    private static boolean isParentFirst(String name) {
        return PARENT_FIRST_PREFIXES.stream().anyMatch(name::startsWith);
    }

    public String pluginName() {
        return pluginName;
    }

    public int loadedCount() {
        return loaded.get();
    }
}
