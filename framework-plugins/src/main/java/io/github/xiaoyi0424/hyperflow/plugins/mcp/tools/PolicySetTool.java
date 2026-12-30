package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;
import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;

import java.util.Map;
import java.util.Set;

/**
 * 策略写入：仅允许白名单键与非负有限数值，防止 AI/Agent 注入非法或破坏性配置。
 * 权限与审计仍由 McpGovernance 强制，热更新经 PolicyPort 进入宿主策略仓库。
 */
public final class PolicySetTool implements McpTool {
    private static final Set<String> ALLOWED_KEYS = Set.of(
            "rateLimit.stableQps", "rateLimit.warmUpFactor", "rateLimit.warmUpWindowMs",
            "bulkhead.maxConcurrentPerGroup", "bulkhead.maxWaitMs",
            "timeout.budgetMs", "circuit.failureThreshold", "circuit.openWindowMs");

    private final PolicyPort policyPort;

    public PolicySetTool(PolicyPort policyPort) {
        this.policyPort = policyPort;
    }

    @Override
    public String name() {
        return "policy.set";
    }

    @Override
    public String description() {
        return "Update a whitelisted stability policy key with hot reload";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(
                McpSchemas.string("action", true),
                McpSchemas.string("key", true),
                McpSchemas.string("value", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object action = request.arguments().get("action");
        Object key = request.arguments().get("key");
        Object value = request.arguments().get("value");
        if (action == null || String.valueOf(action).isBlank()
                || key == null || !ALLOWED_KEYS.contains(String.valueOf(key))
                || value == null) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "action, whitelisted key and value are required");
        }
        try {
            double parsed = Double.parseDouble(String.valueOf(value));
            if (!Double.isFinite(parsed) || parsed <= 0) {
                return McpResult.error("MCP.INVALID_ARGUMENT", "value must be a positive finite number");
            }
        } catch (NumberFormatException e) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "value must be numeric");
        }
        policyPort.set(String.valueOf(action), String.valueOf(key), String.valueOf(value));
        return McpResult.ok(Map.of("action", String.valueOf(action),
                "key", String.valueOf(key), "value", String.valueOf(value)));
    }
}
