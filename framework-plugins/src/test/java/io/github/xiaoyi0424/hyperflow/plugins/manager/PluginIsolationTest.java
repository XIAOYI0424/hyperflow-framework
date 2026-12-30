package io.github.xiaoyi0424.hyperflow.plugins.manager;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 插件类加载隔离与资源配额测试。 */
class PluginIsolationTest {

    @TempDir
    Path tempDir;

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

    private Path compileDummy(String dirName, String marker, String className) throws Exception {
        Path root = tempDir.resolve(dirName);
        Path pkg = root.resolve("demo");
        Files.createDirectories(pkg);
        Path source = pkg.resolve(className + ".java");
        Files.writeString(source, "package demo; public final class " + className
                + " implements io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin {"
                + " public String name() { return \"" + marker + "\"; }"
                + " public String version() { return \"1.0.0\"; } }");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        int exit = compiler.run(null, null, null, "-classpath", System.getProperty("java.class.path"),
                "-d", root.toString(), source.toString());
        assertEquals(0, exit, "dummy plugin source must compile");
        return root;
    }

    @Test
    void pluginsAreIsolatedButShareSpiTypes() throws Exception {
        Path first = compileDummy("p1", "alpha", "PluginImpl");
        Path second = compileDummy("p2", "beta", "PluginImpl");
        ClassLoader parent = getClass().getClassLoader();

        IsolatedPluginClassLoader loaderA = new IsolatedPluginClassLoader("p1",
                new URL[]{first.toUri().toURL()}, parent, 16);
        IsolatedPluginClassLoader loaderB = new IsolatedPluginClassLoader("p2",
                new URL[]{second.toUri().toURL()}, parent, 16);

        Class<?> classA = loaderA.loadClass("demo.PluginImpl");
        Class<?> classB = loaderB.loadClass("demo.PluginImpl");
        assertNotSame(classA, classB, "不同插件的同名类必须隔离");
        assertTrue(Plugin.class.isAssignableFrom(classA), "SPI 类型由父加载器共享");
        assertTrue(Plugin.class.isAssignableFrom(classB));
        assertSame(Command.class, loaderA.loadClass(Command.class.getName()),
                "Domain 契约类必须父优先，避免类型身份分裂");
        assertEquals("alpha", ((Plugin) classA.getConstructor().newInstance()).name());
        assertEquals("beta", ((Plugin) classB.getConstructor().newInstance()).name());
        assertEquals(1, loaderA.loadedCount(), "父优先类不占用插件类加载配额");
        loaderA.close();
        loaderB.close();
    }

    @Test
    void classAndRegistryQuotasFailClosed() throws Exception {
        Path root = compileDummy("quota", "q", "PluginImpl");
        IsolatedPluginClassLoader tight = new IsolatedPluginClassLoader("tight",
                new URL[]{root.toUri().toURL()}, getClass().getClassLoader(), 1);
        assertNotNull(tight.loadClass("demo.PluginImpl"));
        assertThrows(ClassNotFoundException.class, () -> tight.loadClass("demo.PluginImpl$Missing"));
        tight.close();

        PluginQuota quota = new PluginQuota(1, 32, 8);
        PluginRegistry registry = new PluginRegistry(new PluginManager(), Set.of("spi.plugin:1"), quota);
        PluginDescriptor descriptor = PluginDescriptor.of("p1", "1.0.0", "MIT", Set.of(), Set.of("spi.plugin:1"));
        registry.register(plugin("p1"), Map.of("k", "v"), descriptor);
        assertThrows(IllegalArgumentException.class, () -> registry.register(plugin("p2"), Map.of(),
                PluginDescriptor.of("p2", "1.0.0", "MIT", Set.of(), Set.of("spi.plugin:1"))),
                "插件数量配额生效");
        assertThrows(IllegalArgumentException.class, () -> registry.register(plugin("p3"),
                Map.of("longKey", "x".repeat(100)),
                PluginDescriptor.of("p3", "1.0.0", "MIT", Set.of(), Set.of("spi.plugin:1"))),
                "隔离配置大小配额生效");

        PluginIsolationManager isolation = new PluginIsolationManager(quota, getClass().getClassLoader());
        IsolatedPluginClassLoader loader = isolation.create("p1", new URL[]{root.toUri().toURL()});
        assertEquals(1, isolation.activeCount());
        assertSame(loader, isolation.loader("p1"));
        isolation.close("p1");
        assertEquals(0, isolation.activeCount());
    }
}
