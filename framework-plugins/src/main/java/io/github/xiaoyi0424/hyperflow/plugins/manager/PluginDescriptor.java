package io.github.xiaoyi0424.hyperflow.plugins.manager;

import java.util.Set;

/**
 * 插件描述符：声明插件版本、许可、提供与依赖的 SPI 契约版本及产物校验和。
 *
 * @param name         插件名（与 Plugin.name() 一致）
 * @param version      语义化版本（major.minor.patch）
 * @param license      MIT / Apache-2.0 / BSD-3-Clause 白名单
 * @param providedSpis 本插件提供的 SPI 契约及主版本，如 {@code spi.mcp:1}
 * @param requiredSpis 依赖的 SPI 契约及主版本，如 {@code spi.plugin:1}
 * @param sha256       可选产物摘要（用于供应链校验）
 */
public record PluginDescriptor(
        String name,
        String version,
        String license,
        Set<String> providedSpis,
        Set<String> requiredSpis,
        String sha256) {

    public static final Set<String> ALLOWED_LICENSES = Set.of("MIT", "Apache-2.0", "BSD-3-Clause");

    public PluginDescriptor {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Plugin name is required");
        }
        if (version == null || !version.matches("\\d+\\.\\d+\\.\\d+(-[A-Za-z0-9.-]+)?")) {
            throw new IllegalArgumentException("Plugin version must be semantic: " + version);
        }
        if (license == null || !ALLOWED_LICENSES.contains(license)) {
            throw new IllegalArgumentException("Forbidden or missing plugin license: " + license);
        }
        providedSpis = providedSpis == null ? Set.of() : Set.copyOf(providedSpis);
        requiredSpis = requiredSpis == null ? Set.of() : Set.copyOf(requiredSpis);
        sha256 = sha256 == null ? "" : sha256;
    }

    public static PluginDescriptor of(String name, String version, String license,
                                      Set<String> providedSpis, Set<String> requiredSpis) {
        return new PluginDescriptor(name, version, license, providedSpis, requiredSpis, "");
    }

    public static boolean isLicenseAllowed(String license) {
        return license != null && ALLOWED_LICENSES.contains(license);
    }
}
