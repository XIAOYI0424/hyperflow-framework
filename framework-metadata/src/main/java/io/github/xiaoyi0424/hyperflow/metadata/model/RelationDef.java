package io.github.xiaoyi0424.hyperflow.metadata.model;

import java.util.Objects;

/**
 * 模型关系声明（一对多）：子表通过外键字段关联父表记录。
 *
 * @param name             关系名（如 "items"，用于 /api/{table}/{id}/items 查询）
 * @param parentModel      父模型名（如 "Order"）
 * @param childModel       子模型名（如 "OrderItem"）
 * @param childForeignKey  子表指向父表的外键字段（如 "order_id"）
 * @param parentKey        父表关联键（默认主键，如 "id"）
 */
public record RelationDef(
        String name,
        String parentModel,
        String childModel,
        String childForeignKey,
        String parentKey) {

    public RelationDef {
        if (name == null || !name.matches("[a-z][a-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid relation name: " + name);
        }
        parentModel = Objects.requireNonNull(parentModel, "parentModel");
        childModel = Objects.requireNonNull(childModel, "childModel");
        childForeignKey = Objects.requireNonNull(childForeignKey, "childForeignKey");
        parentKey = parentKey == null || parentKey.isBlank() ? "id" : parentKey;
    }

    public static RelationDef oneToMany(String name, String parentModel, String childModel,
                                        String childForeignKey) {
        return new RelationDef(name, parentModel, childModel, childForeignKey, "id");
    }
}
