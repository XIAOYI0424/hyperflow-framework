package io.github.xiaoyi0424.hyperflow.metadata.validation;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;

import java.util.HashSet;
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
        for (FieldDef field : model.fields()) {
            if (!names.add(field.name())) {
                throw new IllegalArgumentException("Duplicate field: " + field.name());
            }
        }
        if (model.dataPermField() != null && !names.contains(model.dataPermField())) {
            throw new IllegalArgumentException("dataPermField not in fields: " + model.dataPermField());
        }
        if (model.tenantScoped() && !names.contains("tenant_id")) {
            throw new IllegalArgumentException("tenantScoped model requires tenant_id field: " + model.name());
        }
    }
}
