package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.plugins.ai.AiDraftService;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.LinkedHashMap;
import java.util.Map;

/** AI 生成草案：只输出待审产物，绝不直接修改元数据或运行期状态。 */
public final class AiDraftTool implements McpTool {
    private final AiDraftService drafts;

    public AiDraftTool(AiDraftService drafts) {
        this.drafts = drafts;
    }

    @Override
    public String name() {
        return "ai.draft";
    }

    @Override
    public String description() {
        return "Generate a PENDING_REVIEW module draft (metadata + handler skeleton + policy suggestion)";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(McpSchemas.string("requirement", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object raw = request.arguments().get("requirement");
        if (raw == null || String.valueOf(raw).isBlank()) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "requirement is required");
        }
        AiDraftService.Draft draft = drafts.generate(String.valueOf(raw), request.identity());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draftId", draft.draftId());
        out.put("status", draft.status().name());
        out.put("model", draft.model().name());
        out.put("ddl", draft.plan().ddl());
        out.put("handlerSource", draft.handlerSource());
        out.put("suggestedPolicy", draft.suggestion().policy());
        out.put("rationale", draft.suggestion().rationale());
        return McpResult.ok(out);
    }
}
