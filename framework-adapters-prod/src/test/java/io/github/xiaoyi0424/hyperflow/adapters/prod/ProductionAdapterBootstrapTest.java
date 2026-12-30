package io.github.xiaoyi0424.hyperflow.adapters.prod;

import io.github.xiaoyi0424.hyperflow.adapters.production.AdapterRegistry;
import io.github.xiaoyi0424.hyperflow.spi.adapter.ExternalAdapterDescriptor;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 生产适配器目录与 fail-closed 健康治理测试。 */
class ProductionAdapterBootstrapTest {

    @Test
    void catalogCoversAllRequiredPortsWithAllowedLicenses() {
        Set<String> ports = Set.copyOf(ProductionAdapterCatalog.descriptors().stream()
                .map(ExternalAdapterDescriptor::port).toList());
        assertEquals(AdapterRegistry.REQUIRED_PORTS, ports);
        assertTrue(ProductionAdapterCatalog.descriptors().stream()
                .allMatch(d -> ExternalAdapterDescriptor.isLicenseAllowed(d.license())));
        assertEquals(8, ProductionAdapterCatalog.byName().size());
    }

    @Test
    void probesAreFailClosedUntilHostBindsLiveClients() {
        ProductionAdapterBootstrap bootstrap = new ProductionAdapterBootstrap();
        assertFalse(bootstrap.allHealthy(), "实体客户端未接入时不得就绪");
        assertFalse((Boolean) bootstrap.healthSnapshot().get("healthy"));
        assertTrue(((Set<?>) bootstrap.healthSnapshot().get("missingPorts")).isEmpty(),
                "端口声明完整，但健康探针尚未就绪");

        for (String name : ProductionAdapterCatalog.byName().keySet()) {
            bootstrap.bindProbe(name, () -> true);
        }
        assertTrue(bootstrap.allHealthy(), "全部探针就绪后允许接流");
        assertTrue((Boolean) bootstrap.healthSnapshot().get("healthy"));

        assertThrows(IllegalArgumentException.class, () -> bootstrap.bindProbe("unknown", () -> true));
        assertThrows(IllegalArgumentException.class, () -> ExternalAdapterDescriptor.forPort(
                "agpl", "RecordStorePort", "impl", "AGPL-3.0"));
    }
}
