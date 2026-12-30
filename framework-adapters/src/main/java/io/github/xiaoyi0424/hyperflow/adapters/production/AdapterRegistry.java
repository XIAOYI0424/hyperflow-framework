package io.github.xiaoyi0424.hyperflow.adapters.production;

import io.github.xiaoyi0424.hyperflow.spi.adapter.AdapterHealthProbe;
import io.github.xiaoyi0424.hyperflow.spi.adapter.ExternalAdapterDescriptor;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 生产适配器注册表：按端口管理生产实现，强制许可白名单与端口覆盖，
 * 汇总健康探针状态供就绪/存活探针与灰度发布使用。
 */
public final class AdapterRegistry {

    public static final Set<String> REQUIRED_PORTS = Set.of(
            "RecordStorePort", "CachePort", "OutboxPort", "EventBus",
            "PolicyPort", "GatewayRouter", "AuditSink", "MetricsRegistry");

    private final Set<String> requiredPorts;
    private final boolean strictCoverage;
    private final Map<String, ExternalAdapterDescriptor> descriptors = new LinkedHashMap<>();
    private final Map<String, AdapterHealthProbe> probes = new LinkedHashMap<>();

    public AdapterRegistry() {
        this(REQUIRED_PORTS, true);
    }

    public AdapterRegistry(Set<String> requiredPorts, boolean strictCoverage) {
        this.requiredPorts = requiredPorts == null ? Set.of() : Set.copyOf(requiredPorts);
        this.strictCoverage = strictCoverage;
    }

    public void register(ExternalAdapterDescriptor descriptor, AdapterHealthProbe probe) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(probe, "probe");
        if (descriptors.containsKey(descriptor.name())) {
            throw new IllegalArgumentException("Duplicate adapter: " + descriptor.name());
        }
        if (!requiredPorts.isEmpty() && !requiredPorts.contains(descriptor.port())) {
            throw new IllegalArgumentException("Unknown port: " + descriptor.port());
        }
        descriptors.put(descriptor.name(), descriptor);
        probes.put(descriptor.name(), probe);
    }

    public boolean allHealthy() {
        if (strictCoverage) {
            Set<String> covered = new LinkedHashSet<>();
            for (ExternalAdapterDescriptor d : descriptors.values()) {
                covered.add(d.port());
            }
            if (!covered.containsAll(requiredPorts)) {
                return false;
            }
        }
        for (Map.Entry<String, AdapterHealthProbe> entry : probes.entrySet()) {
            try {
                if (!entry.getValue().healthy()) {
                    return false;
                }
            } catch (RuntimeException e) {
                return false;
            }
        }
        return true;
    }

    /** 替换已注册适配器的健康探针（用于从 fail-closed 占位切换到真实中间件探测）。 */
    public void bindProbe(String adapterName, AdapterHealthProbe probe) {
        Objects.requireNonNull(probe, "probe");
        if (!descriptors.containsKey(adapterName)) {
            throw new IllegalArgumentException("Unknown adapter: " + adapterName);
        }
        probes.put(adapterName, probe);
    }

    public Optional<ExternalAdapterDescriptor> forPort(String port) {
        return descriptors.values().stream()
                .filter(d -> d.port().equals(port))
                .findFirst();
    }

    public Map<String, Object> healthSnapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("healthy", allHealthy());
        Map<String, Object> adapters = new LinkedHashMap<>();
        for (ExternalAdapterDescriptor d : descriptors.values()) {
            boolean healthy;
            try {
                healthy = probes.get(d.name()).healthy();
            } catch (RuntimeException e) {
                healthy = false;
            }
            adapters.put(d.name(), Map.of(
                    "port", d.port(),
                    "implementation", d.implementation(),
                    "license", d.license(),
                    "healthy", healthy));
        }
        out.put("adapters", adapters);
        out.put("missingPorts", missingPorts());
        return out;
    }

    private Set<String> missingPorts() {
        Set<String> covered = new LinkedHashSet<>();
        for (ExternalAdapterDescriptor d : descriptors.values()) {
            covered.add(d.port());
        }
        Set<String> missing = new LinkedHashSet<>(requiredPorts);
        missing.removeAll(covered);
        return Set.copyOf(missing);
    }
}
