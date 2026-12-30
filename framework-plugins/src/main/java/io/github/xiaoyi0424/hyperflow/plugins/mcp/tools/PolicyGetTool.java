package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;
import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;

import java.util.Map;

/** 策略查询：读取外部化策略仓库当前生效值。 */
public final class PolicyGetTool implements McpTool {
    private final PolicyPort policyPort;

    public PolicyGetTool(PolicyPort policyPort) {
        this.policyPort = policyPort;
    }

    @Override
    public String name() {
        return "policy.get";
    }

    @Override
    public String description() {
        return "Read externalized stability policy for an action";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(McpSchemas.string("action", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object raw = request.arguments().get("action");
        if (raw == null || String.valueOf(raw).isBlank()) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "action is required");
        }
        return McpResult.ok(Map.of("action", String.valueOf(raw),
                "policy", policyPort.snapshot(String.valueOf(raw))));
    }
}
