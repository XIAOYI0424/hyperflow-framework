package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.plugins.ai.AiDraftService;
import io.github.xiaoyi0424.hyperflow.plugins.ai.HandlerSkeletonGenerator;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.Map;

/** 将「已人工审批」的 AI 草案编译为 ExecutionPlan 并写入 Fail-static 本地缓存。 */
public final class ModelCompileTool implements McpTool {
    private final AiDraftService drafts;
    private final ExecutionPlanStore planStore;
    private final ModelCompiler compiler = new ModelCompiler();

    public ModelCompileTool(AiDraftService drafts, ExecutionPlanStore planStore) {
        this.drafts = drafts;
        this.planStore = planStore;
    }

    @Override
    public String name() {
        return "model.compile";
    }

    @Override
    public String description() {
        return "Compile an APPROVED AI draft into a versioned ExecutionPlan";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(McpSchemas.string("draftId", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object draftId = request.arguments().get("draftId");
        if (draftId == null || String.valueOf(draftId).isBlank()) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "draftId is required");
        }
        AiDraftService.Draft draft = drafts.approvedDraft(String.valueOf(draftId));
        HandlerSkeletonGenerator.validateImports(draft.handlerSource());
        ExecutionPlan plan = compiler.compile(draft.model());
        planStore.put(plan);
        return McpResult.ok(Map.of("name", plan.modelName(), "version", plan.version(),
                "tableName", plan.tableName(), "ddl", plan.ddl(),
                "reviewer", draft.reviewer() == null ? "" : draft.reviewer()));
    }
}
