package io.github.xiaoyi0424.hyperflow.metadata.compile;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.validation.ModelValidator;

import java.util.ArrayList;
import java.util.List;

/** 元数据编译器：ModelDef → 版本化不可变 ExecutionPlan，并生成 DDL。 */
public final class ModelCompiler {

    public ExecutionPlan compile(ModelDef model) {
        ModelValidator.validate(model);
        String tableName = "t_" + toSnakeCase(model.name());
        String primaryKey = model.fields().stream()
                .filter(FieldDef::primaryKey)
                .findFirst()
                .orElseThrow()
                .name();
        String ddl = generateDdl(tableName, model);
        return new ExecutionPlan(
                model.name(), model.version(), tableName, ddl, model.fields(),
                primaryKey, model.tenantScoped(), model.dataPermField(), model.cacheTtlSec(),
                model.fieldRules(), model.relations());
    }

    private String generateDdl(String tableName, ModelDef model) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE TABLE " + tableName + " (");
        List<String> columns = new ArrayList<>();
        for (FieldDef f : model.fields()) {
            String col = "  " + f.name() + " " + f.type().sqlType()
                    + (f.nullable() ? "" : " NOT NULL")
                    + (f.primaryKey() ? " PRIMARY KEY" : "")
                    + (f.unique() && !f.primaryKey() ? " UNIQUE" : "");
            columns.add(col);
        }
        lines.add(String.join(",\n", columns));
        lines.add(");");
        for (FieldDef f : model.fields()) {
            if (f.indexed() && !f.primaryKey()) {
                lines.add("CREATE INDEX idx_" + tableName + "_" + f.name()
                        + " ON " + tableName + " (" + f.name() + ");");
            }
        }
        if (model.tenantScoped()) {
            lines.add("CREATE INDEX idx_" + tableName + "_tenant ON " + tableName + " (tenant_id);");
        }
        return String.join("\n", lines);
    }

    private static String toSnakeCase(String camel) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < camel.length(); i++) {
            char c = camel.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0) {
                    sb.append('_');
                }
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
