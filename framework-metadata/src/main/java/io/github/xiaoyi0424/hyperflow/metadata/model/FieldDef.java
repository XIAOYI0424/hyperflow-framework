package io.github.xiaoyi0424.hyperflow.metadata.model;

/**
 * 字段定义：声明式元数据的原子单元。
 *
 * @param name       字段名（下划线命名）
 * @param type       字段类型
 * @param primaryKey 是否主键
 * @param nullable   是否可空
 * @param indexed    是否建索引
 * @param unique     是否唯一
 * @param sensitive  是否敏感字段（列级权限控制，查询时按角色脱敏/隐藏）
 * @param label      展示名（用于管理界面与 OpenAPI）
 */
public record FieldDef(
        String name,
        FieldType type,
        boolean primaryKey,
        boolean nullable,
        boolean indexed,
        boolean unique,
        boolean sensitive,
        String label) {

    public FieldDef {
        if (name == null || !name.matches("[a-z][a-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid field name: " + name);
        }
        if (type == null) {
            throw new IllegalArgumentException("Field type required for: " + name);
        }
        if (label == null) {
            label = name;
        }
    }

    public static FieldDef pk(String name, FieldType type) {
        return new FieldDef(name, type, true, false, false, true, false, name);
    }

    public static FieldDef of(String name, FieldType type) {
        return new FieldDef(name, type, false, true, false, false, false, name);
    }

    public FieldDef withIndex() {
        return new FieldDef(name, type, primaryKey, nullable, true, unique, sensitive, label);
    }

    public FieldDef required() {
        return new FieldDef(name, type, primaryKey, false, indexed, unique, sensitive, label);
    }

    public FieldDef withSensitive() {
        return new FieldDef(name, type, primaryKey, nullable, indexed, unique, true, label);
    }

    public FieldDef withUnique() {
        return new FieldDef(name, type, primaryKey, nullable, indexed, true, sensitive, label);
    }
}
