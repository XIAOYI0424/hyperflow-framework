package io.github.xiaoyi0424.hyperflow.adapters.prod;

import io.github.xiaoyi0424.hyperflow.adapters.production.AdapterRegistry;
import io.github.xiaoyi0424.hyperflow.spi.adapter.AdapterHealthProbe;
import io.github.xiaoyi0424.hyperflow.spi.adapter.ExternalAdapterDescriptor;

import java.util.Map;
import java.util.Objects;

/**
 * 生产适配器装配骨架：按目录注册全部 8 个端口的描述符，健康探针默认 fail-closed，
 * 只有宿主完成真实中间件客户端接入并 {@link #bindProbe} 后才允许就绪接流。
 */
public final class ProductionAdapterBootstrap {

    private final AdapterRegistry registry = new AdapterRegistry();

    public ProductionAdapterBootstrap() {
        for (ExternalAdapterDescriptor descriptor : ProductionAdapterCatalog.descriptors()) {
            registry.register(descriptor, () -> false);
        }
    }

    /** 绑定真实中间件健康探针；仅在探针确认可用时才将适配器计入就绪容量。 */
    public void bindProbe(String adapterName, AdapterHealthProbe probe) {
        Objects.requireNonNull(probe, "probe");
        if (!ProductionAdapterCatalog.byName().containsKey(adapterName)) {
            throw new IllegalArgumentException("Unknown production adapter: " + adapterName);
        }
        registry.bindProbe(adapterName, probe);
    }

    public AdapterRegistry registry() {
        return registry;
    }

    public boolean allHealthy() {
        return registry.allHealthy();
    }

    public Map<String, Object> healthSnapshot() {
        return registry.healthSnapshot();
    }
}
