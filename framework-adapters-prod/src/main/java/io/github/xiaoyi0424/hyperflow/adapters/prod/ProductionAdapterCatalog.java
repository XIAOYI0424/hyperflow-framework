package io.github.xiaoyi0424.hyperflow.adapters.prod;

import io.github.xiaoyi0424.hyperflow.spi.adapter.ExternalAdapterDescriptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生产适配器目录：与 {@code deploy/production-adapters.yaml} 一一对应。
 *
 * <p>所有描述符仅声明端口、实现名与许可，不绑定任何第三方客户端；
 * 真实中间件客户端由宿主按此契约在 {@link ProductionAdapterBootstrap} 中注入探针与实现。
 */
public final class ProductionAdapterCatalog {

    private static final List<ExternalAdapterDescriptor> DESCRIPTORS = List.of(
            ExternalAdapterDescriptor.forPort("recordStore", "RecordStorePort",
                    "ShardingSphere-JDBC", "Apache-2.0",
                    "read-write-splitting", "sharding", "tenant-routing"),
            ExternalAdapterDescriptor.forPort("cache", "CachePort",
                    "Redis", "BSD-3-Clause",
                    "resilient-cache", "hotspot-replication"),
            ExternalAdapterDescriptor.forPort("outbox", "OutboxPort",
                    "RocketMQ-Transactional-Outbox", "Apache-2.0",
                    "transactional-outbox", "at-least-once"),
            ExternalAdapterDescriptor.forPort("eventBus", "EventBus",
                    "RocketMQ", "Apache-2.0",
                    "retry-with-backoff", "dead-letter", "consumer-idempotency"),
            ExternalAdapterDescriptor.forPort("policy", "PolicyPort",
                    "Nacos-Push", "Apache-2.0",
                    "push-hot-reload", "versioned-rollback"),
            ExternalAdapterDescriptor.forPort("gateway", "GatewayRouter",
                    "Apache-ShenYu", "Apache-2.0",
                    "path-routing", "gray-weight", "one-click-rollback"),
            ExternalAdapterDescriptor.forPort("audit", "AuditSink",
                    "ELK", "Apache-2.0",
                    "trace-correlation", "governance-audit"),
            ExternalAdapterDescriptor.forPort("metrics", "MetricsRegistry",
                    "Prometheus-Grafana-SkyWalking", "Apache-2.0",
                    "golden-signals", "alerting", "tracing"));

    private ProductionAdapterCatalog() {
    }

    public static List<ExternalAdapterDescriptor> descriptors() {
        return DESCRIPTORS;
    }

    public static Map<String, ExternalAdapterDescriptor> byName() {
        Map<String, ExternalAdapterDescriptor> out = new LinkedHashMap<>();
        for (ExternalAdapterDescriptor d : DESCRIPTORS) {
            out.put(d.name(), d);
        }
        return out;
    }
}
