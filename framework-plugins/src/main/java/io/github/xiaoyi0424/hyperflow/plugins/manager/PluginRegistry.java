package io.github.xiaoyi0424.hyperflow.plugins.manager;

import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 插件市场注册中心：在 PluginManager 生命周期之上叠加许可白名单、
 * SPI 契约版本兼容性与依赖 Satisfiability 校验。
 *
 * <p>契约版本格式为 {@code spiName:major}，主版本变化视为不兼容；
 * 宿主提供的 SPI 由构造参数注入，插件不得自报宿主能力。
 */
public final class PluginRegistry {
    private final PluginManager manager;
    private final PluginQuota quota;
    private final Map<String, String> hostSpis = new HashMap<>();
    private final Map<String, PluginDescriptor> descriptors = new LinkedHashMap<>();

    public PluginRegistry(PluginManager manager, Set<String> hostContracts) {
        this(manager, hostContracts, PluginQuota.defaults());
    }

    public PluginRegistry(PluginManager manager, Set<String> hostContracts, PluginQuota quota) {
        this.manager = Objects.requireNonNull(manager, "manager");
        this.quota = Objects.requireNonNull(quota, "quota");
        if (hostContracts != null) {
            for (String spi : hostContracts) {
                requireContractFormat(spi);
                String[] parts = spi.split(":");
                hostSpis.put(parts[0], spi);
            }
        }
    }

    public void register(Plugin plugin, Map<String, String> config, PluginDescriptor descriptor) {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(descriptor, "descriptor");
        if (!plugin.name().equals(descriptor.name())) {
            throw new IllegalArgumentException("Descriptor name does not match plugin: " + plugin.name());
        }
        if (descriptors.containsKey(descriptor.name())) {
            throw new IllegalArgumentException("Duplicate plugin descriptor: " + descriptor.name());
        }
        if (descriptors.size() >= quota.maxPlugins()) {
            throw new IllegalArgumentException("Plugin count quota exceeded: " + quota.maxPlugins());
        }
        if (config != null) {
            quota.checkConfig(JsonCodec.toJson(config));
        }
        for (String required : descriptor.requiredSpis()) {
            String[] parts = contractParts(required);
            String provided = descriptor.providedSpis().stream()
                    .filter(s -> s.startsWith(parts[0] + ":"))
                    .findFirst()
                    .orElseGet(() -> hostSpis.get(parts[0]));
            if (provided == null) {
                throw new IllegalArgumentException("Unsatisfied SPI: " + required);
            }
            if (!contractParts(provided)[1].equals(parts[1])) {
                throw new IllegalArgumentException("Incompatible SPI major version: " + required);
            }
        }
        for (String provided : descriptor.providedSpis()) {
            requireContractFormat(provided);
            String[] parts = provided.split(":");
            String existing = hostSpis.get(parts[0]);
            if (existing != null && !contractParts(existing)[1].equals(parts[1])) {
                throw new IllegalArgumentException("Plugin SPI conflicts with host: " + provided);
            }
        }
        manager.register(plugin, config);
        descriptors.put(descriptor.name(), descriptor);
    }

    public PluginDescriptor descriptor(String name) {
        return descriptors.get(name);
    }

    public List<PluginDescriptor> descriptors() {
        return List.copyOf(new ArrayList<>(descriptors.values()));
    }

    public String state(String name) {
        return manager.state(name);
    }

    public PluginManager manager() {
        return manager;
    }

    private static void requireContractFormat(String contract) {
        contractParts(contract);
    }

    private static String[] contractParts(String contract) {
        if (contract == null || !contract.matches("[A-Za-z0-9._-]+:\\d+")) {
            throw new IllegalArgumentException("Invalid SPI contract format: " + contract);
        }
        return contract.split(":");
    }
}
