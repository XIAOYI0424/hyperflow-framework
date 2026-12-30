package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 元数据清单查询：仅返回已编译入本地执行计划的模型。 */
public final class ModelListTool implements McpTool {
    private final ExecutionPlanStore planStore;

    public ModelListTool(ExecutionPlanStore planStore) {
        this.planStore = planStore;
    }

    @Override
    public String name() {
        return "model.list";
    }

    @Override
    public String description() {
        return "List compiled model execution plans";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object();
    }

    @Override
    public McpResult call(McpRequest request) {
        List<Map<String, Object>> models = new ArrayList<>();
        for (ExecutionPlan plan : planStore.latestPlans()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", plan.modelName());
            item.put("version", plan.version());
            item.put("tableName", plan.tableName());
            item.put("tenantScoped", plan.tenantScoped());
            item.put("primaryKey", plan.primaryKey());
            models.add(item);
        }
        return McpResult.ok(Map.of("models", models));
    }
}
