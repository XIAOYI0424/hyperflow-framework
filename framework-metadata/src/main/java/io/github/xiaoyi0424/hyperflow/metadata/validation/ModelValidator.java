package io.github.xiaoyi0424.hyperflow.metadata.validation;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 元数据校验：编译前拦截非法模型定义。 */
public final class ModelValidator {

    private ModelValidator() {
    }

    public static void validate(ModelDef model) {
        if (model.fields().isEmpty()) {
            throw new IllegalArgumentException("Model must declare at least one field: " + model.name());
        }
        long pkCount = model.fields().stream().filter(FieldDef::primaryKey).count();
        if (pkCount != 1) {
            throw new IllegalArgumentException("Model must declare exactly one primary key: " + model.name());
        }
        Set<String> names = new HashSet<>();
        Map<String, FieldDef> byName = new java.util.LinkedHashMap<>();
        for (FieldDef field : model.fields()) {
            if (!names.add(field.name())) {
                throw new IllegalArgumentException("Duplicate field: " + field.name());
            }
            byName.put(field.name(), field);
        }
        if (model.dataPermField() != null && !names.contains(model.dataPermField())) {
            throw new IllegalArgumentException("dataPermField not in fields: " + model.dataPermField());
        }
        if (model.tenantScoped() && !names.contains("tenant_id")) {
            throw new IllegalArgumentException("tenantScoped model requires tenant_id field: " + model.name());
        }
        validateRules(model, byName);
        validateRelations(model, byName);
    }

    private static void validateRelations(ModelDef model, Map<String, FieldDef> byName) {
        Set<String> relationNames = new HashSet<>();
        for (var relation : model.relations()) {
            if (!relationNames.add(relation.name())) {
                throw new IllegalArgumentException("Duplicate relation: " + relation.name());
            }
            if (!relation.parentModel().equals(model.name())) {
                throw new IllegalArgumentException(
                        "Relation parentModel must equal model name: " + relation.name());
            }
            if (!byName.containsKey(relation.parentKey())) {
                throw new IllegalArgumentException(
                        "Relation parentKey not in parent fields: " + relation.parentKey());
            }
        }
    }

    private static void validateRules(ModelDef model, Map<String, FieldDef> byName) {
        for (Map.Entry<String, FieldRule> entry : model.fieldRules().entrySet()) {
            FieldDef field = byName.get(entry.getKey());
            if (field == null) {
                throw new IllegalArgumentException("Field rule targets unknown field: " + entry.getKey());
            }
            FieldRule rule = entry.getValue();
            if (rule == null) {
                continue;
            }
            boolean numeric = field.type() == FieldType.LONG || field.type() == FieldType.DECIMAL;
            if (rule.hasNumericBound() && !numeric) {
                throw new IllegalArgumentException(
                        "Numeric rule requires LONG/DECIMAL field: " + entry.getKey());
            }
            if ((rule.hasTextConstraint() || !rule.enumValues().isEmpty())
                    && field.type() != FieldType.STRING) {
                throw new IllegalArgumentException(
                        "Text/enum rule requires STRING field: " + entry.getKey());
            }
        }
    }
}
