package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.RelationDef;
import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.governance.FieldMasker;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 通用 CRUD 引擎：基于 ExecutionPlan 自动完成字段校验（必填/类型/声明式规则）、数据权限注入、
 * 列级权限过滤、出口字段脱敏、可选读缓存与存储读写。业务开发者不接触此类，也不写权限 SQL。
 *
 * <p>数据权限由 PermissionProvider 统一注入（如 tenant / self / all），
 * 在运行时对所有查询强制生效，杜绝漏查；出口脱敏由可选 FieldMasker 统一应用。
 * 模型声明 {@code cacheTtlSec > 0} 且注入 {@link CachePort} 时，单条查询走读缓存并在写操作时失效。
 */
public final class CrudEngine {
    private final RecordStorePort store;
    private final PermissionProvider permissionProvider;
    private final FieldMasker fieldMasker;
    private final CachePort cache;

    public CrudEngine(RecordStorePort store, PermissionProvider permissionProvider) {
        this(store, permissionProvider, null, null);
    }

    public CrudEngine(RecordStorePort store, PermissionProvider permissionProvider, FieldMasker fieldMasker) {
        this(store, permissionProvider, fieldMasker, null);
    }

    public CrudEngine(RecordStorePort store, PermissionProvider permissionProvider,
                      FieldMasker fieldMasker, CachePort cache) {
        this.store = Objects.requireNonNull(store, "store");
        this.permissionProvider = Objects.requireNonNull(permissionProvider, "permissionProvider");
        this.fieldMasker = fieldMasker;
        this.cache = cache;
    }

    public Map<String, Object> create(ExecutionPlan plan, Map<String, Object> payload, BizContext ctx) {
        Map<String, Object> record = normalizePayload(plan, payload);
        if (plan.tenantScoped()) {
            record.put("tenant_id", ctx.tenantId());
        }
        PayloadValidator.validate(plan, record);
        Object id = record.get(plan.primaryKey());
        if (id == null) {
            throw new IllegalArgumentException("Missing primary key: " + plan.primaryKey());
        }
        validateUniqueConstraints(plan, record);
        store.insert(plan.tableName(), String.valueOf(id), record);
        evictCache(plan, id);
        return project(plan, record, ctx);
    }

    /** 非主键唯一约束运行时校验：扫描表内已有记录，任一 unique 字段重复即拒绝。 */
    private void validateUniqueConstraints(ExecutionPlan plan, Map<String, Object> record) {
        java.util.List<FieldDef> uniqueFields = new ArrayList<>();
        for (FieldDef field : plan.fields().values()) {
            if (field.unique() && !field.primaryKey()) {
                uniqueFields.add(field);
            }
        }
        if (uniqueFields.isEmpty()) {
            return;
        }
        for (Map<String, Object> existing : store.findAll(plan.tableName())) {
            for (FieldDef field : uniqueFields) {
                Object incoming = record.get(field.name());
                if (incoming != null && java.util.Objects.equals(incoming, existing.get(field.name()))) {
                    throw new IllegalArgumentException(
                            "Duplicate unique field: " + field.name() + " = " + incoming);
                }
            }
        }
    }

    /** 一对多关系查询：按父记录主键值过滤子表外键，并逐条执行权限过滤与出口投影。 */
    public List<Map<String, Object>> findChildren(ExecutionPlan parentPlan, ExecutionPlan childPlan,
                                                   RelationDef relation, Object parentId, BizContext ctx) {
        Object parentKey = findById(parentPlan, parentId, ctx)
                .orElseThrow(() -> new IllegalArgumentException("Parent not found or forbidden: " + parentId))
                .get(relation.parentKey());
        if (parentKey == null) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> rec : store.findAll(childPlan.tableName())) {
            if (java.util.Objects.equals(String.valueOf(rec.get(relation.childForeignKey())),
                    String.valueOf(parentKey)) && allowed(childPlan, rec, ctx)) {
                result.add(project(childPlan, rec, ctx));
            }
        }
        return List.copyOf(result);
    }

    public Optional<Map<String, Object>> findById(ExecutionPlan plan, Object id, BizContext ctx) {
        String cacheKey = cacheKey(plan, id);
        Map<String, Object> raw = cacheKey == null ? null : readCache(cacheKey);
        if (raw == null) {
            raw = store.findById(plan.tableName(), String.valueOf(id)).orElse(null);
            if (raw != null && cacheKey != null) {
                writeCache(cacheKey, raw, plan.cacheTtlSec());
            }
        }
        if (raw == null || !allowed(plan, raw, ctx)) {
            return Optional.empty();
        }
        return Optional.of(project(plan, raw, ctx));
    }

    public List<Map<String, Object>> list(ExecutionPlan plan, BizContext ctx) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> rec : store.findAll(plan.tableName())) {
            if (allowed(plan, rec, ctx)) {
                result.add(project(plan, rec, ctx));
            }
        }
        return List.copyOf(result);
    }

    /** 分页查询：先做权限过滤再分页，保证分页边界不泄漏越权数据。 */
    public PageResult page(ExecutionPlan plan, BizContext ctx, int pageNo, int pageSize) {
        if (pageNo < 1 || pageSize < 1) {
            throw new IllegalArgumentException("pageNo and pageSize must be >= 1");
        }
        List<Map<String, Object>> all = list(plan, ctx);
        int total = all.size();
        int from = Math.min((pageNo - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);
        return new PageResult(all.subList(from, to), total, pageNo, pageSize);
    }

    /**
     * 受治理条件查询：等值过滤/排序优先下推到存储层（候选集仍逐一复核权限），
     * 存储不支持时回退 findAll + 内存过滤；分页在权限过滤之后执行，
     * 返回项经过列级权限投影与脱敏。敏感字段的等值过滤需要列级 all 权限（防探测）。
     */
    public RecordQueryResult query(ExecutionPlan plan, RecordQuery query, BizContext ctx) {
        Objects.requireNonNull(query, "query");
        requireFilterPerm(plan, query, ctx);
        List<Map<String, Object>> candidates = pushDown(plan, query);
        List<Map<String, Object>> permitted = new ArrayList<>();
        for (Map<String, Object> rec : candidates) {
            if (allowed(plan, rec, ctx) && query.matches(rec)) {
                permitted.add(rec);
            }
        }
        long total = permitted.size();
        if (!query.orders().isEmpty()) {
            permitted.sort(query.sortComparator());
        }
        List<Map<String, Object>> pageItems = permitted;
        if (query.paged()) {
            int from = Math.min((query.pageNo() - 1) * query.pageSize(), permitted.size());
            int to = Math.min(from + query.pageSize(), permitted.size());
            pageItems = permitted.subList(from, to);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> rec : pageItems) {
            items.add(project(plan, rec, ctx));
        }
        return new RecordQueryResult(total, items);
    }

    /** 敏感字段等值过滤防护：无列级 all 权限时拒绝按敏感字段探测式过滤。 */
    private void requireFilterPerm(ExecutionPlan plan, RecordQuery query, BizContext ctx) {
        boolean includeSensitive = "all".equalsIgnoreCase(
                permissionProvider.dataPermissionExpression(plan.modelName() + ".columns", ctx));
        if (includeSensitive) {
            return;
        }
        for (String field : query.filters().keySet()) {
            FieldDef fieldDef = plan.field(field).orElse(null);
            if (fieldDef != null && fieldDef.sensitive()) {
                throw new IllegalArgumentException("Filtering on sensitive field requires column permission: "
                        + field);
            }
        }
    }

    /** 查询下推：存储支持时返回候选集（已过滤已排序），否则回退 findAll。 */
    private List<Map<String, Object>> pushDown(ExecutionPlan plan, RecordQuery query) {
        try {
            return store.find(plan.tableName(), query);
        } catch (UnsupportedOperationException fallback) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> rec : store.findAll(plan.tableName())) {
                if (query.matches(rec)) {
                    out.add(rec);
                }
            }
            if (!query.orders().isEmpty()) {
                out.sort(query.sortComparator());
            }
            return out;
        }
    }

    public void delete(ExecutionPlan plan, Object id, BizContext ctx) {
        findById(plan, id, ctx).orElseThrow(() -> new IllegalArgumentException("Not found or forbidden: " + id));
        store.delete(plan.tableName(), String.valueOf(id));
        evictCache(plan, id);
    }

    /**
     * 负载归一化：可空字段显式 null 视为缺省（不写入记录），
     * 非空/未知字段保留原值以便校验给出明确报错。
     */
    private static Map<String, Object> normalizePayload(ExecutionPlan plan, Map<String, Object> payload) {
        Map<String, Object> record = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            if (entry.getValue() == null) {
                FieldDef field = plan.field(entry.getKey()).orElse(null);
                if (field != null && field.nullable() && !field.primaryKey()) {
                    continue;
                }
            }
            record.put(entry.getKey(), entry.getValue());
        }
        return record;
    }

    private boolean allowed(ExecutionPlan plan, Map<String, Object> record, BizContext ctx) {
        if (plan.tenantScoped() && !Objects.equals(record.get("tenant_id"), ctx.tenantId())) {
            return false;
        }
        String expr = permissionProvider.dataPermissionExpression(plan.modelName(), ctx);
        if (expr == null || expr.isBlank() || "all".equalsIgnoreCase(expr)) {
            return true;
        }
        String permField = plan.dataPermField();
        if (permField == null) {
            return false; // fail-closed
        }
        return switch (expr.toLowerCase()) {
            case "self" -> Objects.equals(String.valueOf(record.get(permField)), ctx.userId());
            case "tenant" -> Objects.equals(String.valueOf(record.get(permField)), ctx.tenantId());
            default -> false; // 未知策略 fail-closed
        };
    }

    /** 列级权限：敏感字段按权限投影过滤；出口统一应用可选 FieldMasker 脱敏。 */
    private Map<String, Object> project(ExecutionPlan plan, Map<String, Object> record, BizContext ctx) {
        boolean includeSensitive = "all".equalsIgnoreCase(
                permissionProvider.dataPermissionExpression(plan.modelName() + ".columns", ctx));
        Map<String, Object> out = new LinkedHashMap<>();
        for (String field : plan.visibleFields(includeSensitive)) {
            if (record.containsKey(field)) {
                out.put(field, record.get(field));
            }
        }
        if (fieldMasker != null) {
            out = new LinkedHashMap<>(fieldMasker.mask(out));
        }
        return Map.copyOf(out);
    }

    private String cacheKey(ExecutionPlan plan, Object id) {
        if (cache == null || plan.cacheTtlSec() <= 0) {
            return null;
        }
        return "crud:" + plan.modelName() + ":" + id;
    }

    private Map<String, Object> readCache(String key) {
        try {
            Optional<Object> cached = cache.get(key);
            if (cached.isPresent() && cached.get() instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    copy.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                return copy;
            }
        } catch (RuntimeException ignored) {
            // 缓存不可用时降级直连存储
        }
        return null;
    }

    private void writeCache(String key, Map<String, Object> raw, long ttlSeconds) {
        try {
            cache.put(key, new LinkedHashMap<>(raw), ttlSeconds);
        } catch (RuntimeException ignored) {
            // 缓存写入失败不影响本次请求
        }
    }

    private void evictCache(ExecutionPlan plan, Object id) {
        String key = cacheKey(plan, id);
        if (key == null) {
            return;
        }
        try {
            cache.evict(key);
        } catch (RuntimeException ignored) {
            // 失效失败由 TTL 兜底
        }
    }
}
