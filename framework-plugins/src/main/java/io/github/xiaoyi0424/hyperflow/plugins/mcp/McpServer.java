package io.github.xiaoyi0424.hyperflow.plugins.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.plugins.ai.AiDraftService;
import io.github.xiaoyi0424.hyperflow.plugins.ai.AiErrorCode;
import io.github.xiaoyi0424.hyperflow.plugins.ai.RuleBasedAiModel;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.AiDraftTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.AiReviewTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.ModelCompileTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.ModelGetTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.ModelListTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.PolicyGetTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.PolicySetTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.PolicySuggestTool;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.RecordQueryTool;
import io.github.xiaoyi0424.hyperflow.spi.ai.AiModel;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryPort;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpToolCommand;
import io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin;
import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * plugin-ai-mcp：把框架能力暴露为 MCP Server（JSON-RPC 2.0，纯 JDK 实现）。
 *
 * <p>治理铁律：
 * <ol>
 *   <li>调用者身份由宿主认证层传入，不信客户端自报身份；</li>
 *   <li>tools/list 只暴露调用者有权使用的工具，tools/call 强制走 McpGovernance；</li>
 *   <li>每次调用经 RBAC → StabilityPipeline → AuditSink → Outbox，AI 无法绕过；</li>
 *   <li>AI 生成物必须经人工 review 才能通过 model.compile 生效。</li>
 * </ol>
 */
public final class McpServer implements Plugin {
    public static final String PLUGIN_NAME = "plugin-ai-mcp";
    public static final String PROTOCOL_VERSION = "2024-11-05";

    private final McpGovernance governance;
    private final Map<String, McpTool> tools = new LinkedHashMap<>();
    private AiDraftService draftService;

    public McpServer(McpGovernance governance) {
        this.governance = java.util.Objects.requireNonNull(governance, "governance");
    }

    /** 一键装配内置 MCP 工具集与 AI 交付流水线（默认离线确定性 AiModel）。 */
    public static McpServer builtin(McpGovernance governance, ExecutionPlanStore planStore,
                                    PolicyPort policyPort, RecordQueryPort queryPort) {
        return builtin(governance, planStore, policyPort, queryPort, new RuleBasedAiModel());
    }

    /** 可替换 AiModel（如 LlmAiModelAdapter）的一键装配。 */
    public static McpServer builtin(McpGovernance governance, ExecutionPlanStore planStore,
                                    PolicyPort policyPort, RecordQueryPort queryPort, AiModel aiModel) {
        AiDraftService drafts = new AiDraftService(aiModel, governance);
        McpServer server = new McpServer(governance);
        server.draftService = drafts;
        server.register(new ModelListTool(planStore));
        server.register(new ModelGetTool(planStore));
        server.register(new RecordQueryTool(queryPort));
        server.register(new PolicyGetTool(policyPort));
        server.register(new PolicySuggestTool());
        server.register(new PolicySetTool(policyPort));
        server.register(new AiDraftTool(drafts));
        server.register(new AiReviewTool(drafts));
        server.register(new ModelCompileTool(drafts, planStore));
        return server;
    }

    public void register(McpTool tool) {
        tools.put(tool.name(), tool);
    }

    public List<String> toolNames() {
        return List.copyOf(tools.keySet());
    }

    public AiDraftService draftService() {
        return draftService;
    }

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public String version() {
        return "2.0.0";
    }

    /** 处理 MCP JSON-RPC 2.0 请求；identity 与 context 必须来自宿主认证，不接受客户端自报。 */
    public String handle(String jsonRpc, Identity identity, BizContext context) {
        Map<String, Object> request;
        try {
            request = JsonCodec.parseObject(jsonRpc);
        } catch (RuntimeException e) {
            return JsonCodec.toJson(rpcError(null, -32700, "Parse error"));
        }
        Object id = request.get("id");
        String method = str(request.get("method"));
        Map<String, Object> params = request.get("params") instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
        return switch (method) {
            case "initialize" -> JsonCodec.toJson(rpcResult(id, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of()),
                    "serverInfo", Map.of("name", name(), "version", version()))));
            case "ping" -> JsonCodec.toJson(rpcResult(id, Map.of()));
            case "tools/list" -> JsonCodec.toJson(rpcResult(id, Map.of("tools", visibleTools(identity))));
            case "tools/call" -> JsonCodec.toJson(rpcResult(id, callTool(params, identity, context)));
            default -> JsonCodec.toJson(rpcError(id, -32601, "Method not found: " + method));
        };
    }

    private List<Map<String, Object>> visibleTools(Identity identity) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (McpTool tool : tools.values()) {
            if (governance.authorize(identity, tool.name())) {
                Map<String, Object> descriptor = new LinkedHashMap<>();
                descriptor.put("name", tool.name());
                descriptor.put("description", tool.description());
                descriptor.put("inputSchema", tool.inputSchema());
                out.add(descriptor);
            }
        }
        return out;
    }

    private Map<String, Object> callTool(Map<String, Object> params, Identity identity, BizContext context) {
        String toolName = str(params.get("name"));
        Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
        McpTool tool = tools.get(toolName);
        if (tool == null) {
            return format(McpResult.error(AiErrorCode.MCP_UNKNOWN_TOOL.code(), "Unknown tool: " + toolName));
        }
        if (!governance.authorize(identity, toolName)) {
            governance.audit(Map.of("kind", "MCP_FORBIDDEN", "tool", toolName,
                    "userId", identity == null ? "anonymous" : identity.userId(),
                    "tenantId", context == null ? "" : context.tenantId()));
            return format(McpResult.error(AiErrorCode.MCP_FORBIDDEN.code(),
                    "Caller lacks permission: mcp." + toolName));
        }
        try {
            McpResult result = governance.execute(toolName, new McpToolCommand(toolName, args), context,
                    (cmd, ctx) -> tool.call(new McpRequest(toolName, args, identity, ctx)));
            return format(result);
        } catch (BizException e) {
            return format(McpResult.error(e.errorCode().code(), e.errorCode().message()));
        } catch (IllegalArgumentException e) {
            return format(McpResult.error(AiErrorCode.MCP_INVALID_ARGUMENT.code(), e.getMessage()));
        }
    }

    private static Map<String, Object> format(McpResult result) {
        String text = result.text().isEmpty()
                ? JsonCodec.toJson(result.structuredContent()) : result.text();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("content", List.of(Map.of("type", "text", "text", text)));
        out.put("isError", result.isError());
        if (!result.structuredContent().isEmpty()) {
            out.put("structuredContent", result.structuredContent());
        }
        return out;
    }

    private static Map<String, Object> rpcResult(Object id, Map<String, Object> result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("result", result);
        return out;
    }

    private static Map<String, Object> rpcError(Object id, int code, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("error", Map.of("code", code, "message", message));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
