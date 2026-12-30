package io.github.xiaoyi0424.hyperflow.spi.adapter;

import java.util.Set;

/**
 * 生产外部适配器描述符：声明适配器实现的端口、具体中间件、许可证与能力标签。
 *
 * <p>只替换实现、不改 SPI 契约；许可证须通过白名单校验，避免引入传染性依赖。
 */
public record ExternalAdapterDescriptor(
        String name,
        String port,
        String implementation,
        String license,
        Set<String> capabilities) {

    public static final Set<String> ALLOWED_LICENSES = Set.of("MIT", "Apache-2.0", "BSD-3-Clause");

    public ExternalAdapterDescriptor {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Adapter name is required");
        }
        if (port == null || port.isBlank()) {
            throw new IllegalArgumentException("Adapter port is required");
        }
        if (implementation == null || implementation.isBlank()) {
            throw new IllegalArgumentException("Adapter implementation is required");
        }
        if (license == null || !ALLOWED_LICENSES.contains(license)) {
            throw new IllegalArgumentException("Forbidden or missing adapter license: " + license);
        }
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    public static ExternalAdapterDescriptor forPort(String name, String port,
                                                    String implementation, String license,
                                                    String... capabilities) {
        return new ExternalAdapterDescriptor(name, port, implementation, license,
                capabilities == null ? Set.of() : Set.of(capabilities));
    }

    public static boolean isLicenseAllowed(String license) {
        return license != null && ALLOWED_LICENSES.contains(license);
    }
}
