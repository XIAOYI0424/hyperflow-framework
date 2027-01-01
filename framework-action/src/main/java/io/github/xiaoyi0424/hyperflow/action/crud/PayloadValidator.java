package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;

import java.util.Map;

/**
 * 通用负载校验器：把 CrudEngine 的「必填/类型/未知字段/声明式规则」校验逻辑
 * 抽为独立可复用组件。
 *
 * <p>业务动作在写入自定义负载前可直接复用模型声明（models.json 的 rules），
 * 无需再手写一遍枚举/长度/范围校验——答题系统实测中
 * {@code normalizeQuestion} 约 60 行手写校验与声明式 rules 重复。
 */
public final class PayloadValidator {

    private PayloadValidator() {
    }

    /**
     * 按执行计划校验负载：必填、类型、未知字段与声明式规则（范围/枚举/长度/正则），
     * 违反时抛出带字段名的 IllegalArgumentException。
     */
    public static void validate(ExecutionPlan plan, Map<String, Object> payload) {
        for (FieldDef field : plan.fields().values()) {
            Object v = payload.get(field.name());
            if (v == null && !field.nullable() && !field.primaryKey()) {
                throw new IllegalArgumentException("Missing required field: " + field.name());
            }
            if (v != null && !matchesType(field, v)) {
                throw new IllegalArgumentException("Type mismatch for field: " + field.name());
            }
        }
        for (String key : payload.keySet()) {
            if (!plan.fields().containsKey(key)) {
                throw new IllegalArgumentException("Unknown field: " + key);
            }
        }
        for (Map.Entry<String, FieldRule> entry : plan.fieldRules().entrySet()) {
            Object value = payload.get(entry.getKey());
            if (value != null && entry.getValue() != null) {
                entry.getValue().validate(entry.getKey(), value);
            }
        }
    }

    private static boolean matchesType(FieldDef field, Object value) {
        return switch (field.type()) {
            case LONG -> value instanceof Long || value instanceof Integer;
            case STRING -> value instanceof String;
            case DECIMAL -> value instanceof Number;
            case BOOLEAN -> value instanceof Boolean;
            case DATETIME -> value instanceof String || value instanceof Long;
        };
    }
}
