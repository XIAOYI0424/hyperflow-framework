package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.RelationDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从 ExecutionPlan 自动生成 OpenAPI 3.0 片段（无需手写接口文档）。 */
public final class OpenApiGenerator {

    public static Map<String, Object> generate(List<ExecutionPlan> plans) {
        Map<String, Object> paths = new LinkedHashMap<>();
        Map<String, Object> schemas = new LinkedHashMap<>();
        for (ExecutionPlan plan : plans) {
            String path = "/api/" + plan.tableName();
            Map<String, Object> props = new LinkedHashMap<>();
            for (FieldDef f : plan.fields().values()) {
                Map<String, Object> fieldMeta = new LinkedHashMap<>();
                fieldMeta.put("type", jsonType(f));
                fieldMeta.put("description", f.label());
                fieldMeta.put("required", !f.nullable() && !f.primaryKey());
                fieldMeta.put("primaryKey", f.primaryKey());
                fieldMeta.put("unique", f.unique());
                fieldMeta.put("sensitive", f.sensitive());
                FieldRule rule = plan.fieldRules().get(f.name());
                if (rule != null) {
                    Map<String, Object> ruleMeta = new LinkedHashMap<>();
                    if (rule.min() != null) ruleMeta.put("min", rule.min());
                    if (rule.max() != null) ruleMeta.put("max", rule.max());
                    if (!rule.enumValues().isEmpty()) ruleMeta.put("enum", rule.enumValues());
                    if (rule.pattern() != null) ruleMeta.put("pattern", rule.pattern());
                    if (rule.minLength() != null) ruleMeta.put("minLength", rule.minLength());
                    if (rule.maxLength() != null) ruleMeta.put("maxLength", rule.maxLength());
                    fieldMeta.put("rule", ruleMeta);
                }
                props.put(f.name(), fieldMeta);
            }
            List<Map<String, Object>> relationMeta = new ArrayList<>();
            for (RelationDef r : plan.relations()) {
                relationMeta.add(Map.of("name", r.name(), "childModel", r.childModel(),
                        "childForeignKey", r.childForeignKey(), "parentKey", r.parentKey()));
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("x-table", plan.tableName());
            schema.put("x-primaryKey", plan.primaryKey());
            schema.put("x-relations", relationMeta);
            schema.put("x-unique", plan.fields().values().stream()
                    .filter(f -> f.unique() && !f.primaryKey()).map(FieldDef::name).toList());
            schemas.put(plan.modelName(), schema);
            Map<String, Object> itemSchema = Map.of("$ref", "#/components/schemas/" + plan.modelName());
            Map<String, Object> get = Map.of(
                    "summary", "List " + plan.modelName(),
                    "responses", Map.of("200", Map.of("description", "OK",
                            "content", Map.of("application/json", Map.of(
                                    "schema", Map.of("type", "array", "items", itemSchema))))));
            Map<String, Object> post = Map.of(
                    "summary", "Create " + plan.modelName(),
                    "responses", Map.of("201", Map.of("description", "Created")));
            paths.put(path, Map.of("get", get, "post", post));
            paths.put(path + "/{id}", Map.of(
                    "get", Map.of("summary", "Get " + plan.modelName() + " by id",
                            "responses", Map.of("200", Map.of("description", "OK"))),
                    "delete", Map.of("summary", "Delete " + plan.modelName() + " by id",
                            "responses", Map.of("204", Map.of("description", "Deleted")))));
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("openapi", "3.0.3");
        doc.put("info", Map.of("title", "HyperFlow Generated API", "version", "0.1.0"));
        doc.put("paths", paths);
        doc.put("components", Map.of("schemas", schemas));
        return doc;
    }

    private static String jsonType(FieldDef field) {
        return switch (field.type()) {
            case LONG -> "integer";
            case DECIMAL -> "number";
            case BOOLEAN -> "boolean";
            case STRING, DATETIME -> "string";
        };
    }

    /** JSON 序列化：统一委托给 control.json.JsonCodec（支持嵌套/完整转义）。 */
    public static String toJson(Object value) {
        return io.github.xiaoyi0424.hyperflow.control.json.JsonCodec.write(value);
    }
}
