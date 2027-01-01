package io.github.xiaoyi0424.hyperflow.metadata.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 业务模型声明：业务开发者只需声明此对象，框架据此自动产出 DDL、CRUD、
 * 参数校验、缓存策略与数据权限注入。
 *
 * @param name          模型名（如 Order → 表 t_order）
 * @param version       模型版本号
 * @param tenantScoped  是否多租户隔离
 * @param dataPermField 行级数据权限绑定字段（如 owner_user_id，取值 self/tenant/all）
 * @param cacheTtlSec   缓存 TTL（秒），0 表示不缓存
 * @param fields        字段列表
 * @param fieldRules    字段级校验规则（字段名 → 规则）
 * @param relations     模型关系（一对多等）
 */
public record ModelDef(
        String name,
        int version,
        boolean tenantScoped,
        String dataPermField,
        long cacheTtlSec,
        List<FieldDef> fields,
        Map<String, FieldRule> fieldRules,
        List<RelationDef> relations) {

    public ModelDef {
        if (name == null || !name.matches("[A-Z][A-Za-z0-9]*")) {
            throw new IllegalArgumentException("Invalid model name: " + name);
        }
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (cacheTtlSec < 0) {
            throw new IllegalArgumentException("cacheTtlSec must be >= 0");
        }
        fields = fields == null ? List.of() : List.copyOf(fields);
        fieldRules = fieldRules == null ? Map.of() : Map.copyOf(fieldRules);
        relations = relations == null ? List.of() : List.copyOf(relations);
    }

    public ModelDef(String name, int version, boolean tenantScoped, String dataPermField,
                    long cacheTtlSec, List<FieldDef> fields) {
        this(name, version, tenantScoped, dataPermField, cacheTtlSec, fields, Map.of(), List.of());
    }

    public ModelDef(String name, int version, boolean tenantScoped, String dataPermField,
                    long cacheTtlSec, List<FieldDef> fields, Map<String, FieldRule> fieldRules) {
        this(name, version, tenantScoped, dataPermField, cacheTtlSec, fields, fieldRules, List.of());
    }

    /** 追加/覆盖一个字段校验规则，返回新模型定义（不可变）。 */
    public ModelDef withFieldRule(String field, FieldRule rule) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(rule, "rule");
        Map<String, FieldRule> copy = new LinkedHashMap<>(fieldRules);
        copy.put(field, rule);
        return new ModelDef(name, version, tenantScoped, dataPermField, cacheTtlSec, fields, copy, relations);
    }

    /** 追加一个模型关系，返回新模型定义（不可变）。 */
    public ModelDef withRelation(RelationDef relation) {
        Objects.requireNonNull(relation, "relation");
        java.util.List<RelationDef> copy = new java.util.ArrayList<>(relations);
        copy.removeIf(r -> r.name().equals(relation.name()));
        copy.add(relation);
        return new ModelDef(name, version, tenantScoped, dataPermField, cacheTtlSec,
                fields, fieldRules, copy);
    }
}
