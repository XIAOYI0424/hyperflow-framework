package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.LinkedHashMap;
import java.util.Map;

/** 元数据详情查询：含字段定义、敏感标记与 DDL，供 AI 理解现有模型。 */
public final class ModelGetTool implements McpTool {
    private final ExecutionPlanStore planStore;

    public ModelGetTool(ExecutionPlanStore planStore) {
        this.planStore = planStore;
    }

    @Override
    public String name() {
        return "model.get";
    }

    @Override
    public String description() {
        return "Get one compiled model execution plan and DDL";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(McpSchemas.string("model", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        String model = str(request.arguments().get("model"));
        ExecutionPlan plan = planStore.latest(model)
                .orElseThrow(() -> new IllegalArgumentException("Unknown model: " + model));
        Map<String, Object> fields = new LinkedHashMap<>();
        for (FieldDef f : plan.fields().values()) {
            fields.put(f.name(), Map.of("type", f.type().name(),
                    "primaryKey", f.primaryKey(), "nullable", f.nullable(),
                    "sensitive", f.sensitive(), "label", f.label()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", plan.modelName());
        out.put("version", plan.version());
        out.put("tableName", plan.tableName());
        out.put("primaryKey", plan.primaryKey());
        out.put("tenantScoped", plan.tenantScoped());
        out.put("dataPermField", plan.dataPermField() == null ? "" : plan.dataPermField());
        out.put("fields", fields);
        out.put("ddl", plan.ddl());
        return McpResult.ok(out);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
