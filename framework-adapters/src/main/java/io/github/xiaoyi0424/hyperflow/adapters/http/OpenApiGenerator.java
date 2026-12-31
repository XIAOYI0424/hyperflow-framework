package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;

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
                props.put(f.name(), Map.of("type", jsonType(f), "description", f.label()));
            }
            schemas.put(plan.modelName(), Map.of("type", "object", "properties", props));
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
