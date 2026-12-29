package io.github.xiaoyi0424.hyperflow.metadata.compile;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 版本化不可变执行计划：由 ModelDef 编译产出。
 * 运行期只依赖此对象，不在线解释原始配置；配合本地缓存实现 Fail-static。
 */
public final class ExecutionPlan {
    private final String modelName;
    private final int version;
    private final String tableName;
    private final String ddl;
    private final Map<String, FieldDef> fields;
    private final String primaryKey;
    private final boolean tenantScoped;
    private final String dataPermField;
    private final long cacheTtlSec;

    public ExecutionPlan(String modelName, int version, String tableName, String ddl,
                         List<FieldDef> fields, String primaryKey, boolean tenantScoped,
                         String dataPermField, long cacheTtlSec) {
        this.modelName = modelName;
        this.version = version;
        this.tableName = tableName;
        this.ddl = ddl;
        Map<String, FieldDef> ordered = new LinkedHashMap<>();
        for (FieldDef field : fields) {
            ordered.put(field.name(), field);
        }
        this.fields = Collections.unmodifiableMap(ordered);
        this.primaryKey = primaryKey;
        this.tenantScoped = tenantScoped;
        this.dataPermField = dataPermField;
        this.cacheTtlSec = cacheTtlSec;
    }

    public String modelName() {
        return modelName;
    }

    public int version() {
        return version;
    }

    public String tableName() {
        return tableName;
    }

    public String ddl() {
        return ddl;
    }

    public Map<String, FieldDef> fields() {
        return fields;
    }

    public Optional<FieldDef> field(String name) {
        return Optional.ofNullable(fields.get(name));
    }

    public String primaryKey() {
        return primaryKey;
    }

    public boolean tenantScoped() {
        return tenantScoped;
    }

    public String dataPermField() {
        return dataPermField;
    }

    public long cacheTtlSec() {
        return cacheTtlSec;
    }

    /** 列级权限：返回允许对外暴露的字段名（排除 sensitive 字段）。 */
    public List<String> visibleFields(boolean includeSensitive) {
        return fields.values().stream()
                .filter(f -> includeSensitive || !f.sensitive())
                .map(FieldDef::name)
                .toList();
    }
}
