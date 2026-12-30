package io.github.xiaoyi0424.hyperflow.adapters.tenant;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多租户隔离路由：支持三种模式可配（独立库 / 独立 schema / 共享表）。
 *
 * <p>- DATABASE：每个租户一个数据源键（库）
 * <p>- SCHEMA：共享数据源，按租户切 schema
 * <p>- SHARED_TABLE：共享表，由行级 tenant_id 过滤（阶段 1 已实现）
 */
public final class TenantIsolationRouter {
    public enum Mode {
        DATABASE, SCHEMA, SHARED_TABLE
    }

    private final Mode mode;
    private final Map<String, String> tenantBindings = new ConcurrentHashMap<>();

    public TenantIsolationRouter(Mode mode) {
        this.mode = mode;
    }

    public void bind(String tenantId, String target) {
        tenantBindings.put(tenantId, target);
    }

    /** 解析数据源键（库/schema 名）；共享表模式返回默认数据源。 */
    public String dataSourceKey(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId");
        return switch (mode) {
            case DATABASE, SCHEMA -> tenantBindings.getOrDefault(tenantId, "default_" + tenantId);
            case SHARED_TABLE -> "shared";
        };
    }

    /** 解析表名前缀（schema 模式用于拼接 schema.table）。 */
    public String qualifiedTable(String tenantId, String table) {
        return switch (mode) {
            case DATABASE -> table;
            case SCHEMA -> dataSourceKey(tenantId) + "." + table;
            case SHARED_TABLE -> table;
        };
    }

    public Mode mode() {
        return mode;
    }
}
