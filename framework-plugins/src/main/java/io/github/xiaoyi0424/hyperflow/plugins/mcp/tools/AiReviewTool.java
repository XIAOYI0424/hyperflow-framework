package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.plugins.ai.AiDraftService;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.Map;

/** 人工 review 门禁：审批人与 AI 提交者必须分离，审批结果统一审计。 */
public final class AiReviewTool implements McpTool {
    private final AiDraftService drafts;

    public AiReviewTool(AiDraftService drafts) {
        this.drafts = drafts;
    }

    @Override
    public String name() {
        return "ai.review";
    }

    @Override
    public String description() {
        return "Approve or reject an AI-generated draft (human reviewer must differ from requester)";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(
                McpSchemas.string("draftId", true),
                McpSchemas.string("decision", true),
                McpSchemas.string("reason", false));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object draftId = request.arguments().get("draftId");
        Object decision = request.arguments().get("decision");
        if (draftId == null || decision == null) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "draftId and decision are required");
        }
        String action = String.valueOf(decision).toUpperCase();
        String reason = request.arguments().get("reason") == null
                ? "" : String.valueOf(request.arguments().get("reason"));
        AiDraftService.Draft draft = switch (action) {
            case "APPROVE" -> drafts.approve(String.valueOf(draftId), request.identity());
            case "REJECT" -> drafts.reject(String.valueOf(draftId), request.identity(), reason);
            default -> throw new IllegalArgumentException("Unsupported decision: " + decision);
        };
        return McpResult.ok(Map.of("draftId", draft.draftId(), "status", draft.status().name(),
                "reviewer", draft.reviewer() == null ? "" : draft.reviewer()));
    }
}
