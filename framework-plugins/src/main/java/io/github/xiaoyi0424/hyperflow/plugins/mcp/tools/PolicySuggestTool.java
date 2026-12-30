package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.plugins.ai.PolicyAdvisor;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.LinkedHashMap;
import java.util.Map;

/** 策略建议（只读）：按容量与 SLO 推导限流/舱壁/超时预算，不直接改写运行期配置。 */
public final class PolicySuggestTool implements McpTool {
    private static final long DEFAULT_SLO_P99_MS = 200;

    @Override
    public String name() {
        return "policy.suggest";
    }

    @Override
    public String description() {
        return "Suggest stability policies (rate limit, bulkhead, timeout) from capacity and SLO";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(
                McpSchemas.number("expectedQps", true),
                McpSchemas.number("writeRatio", false),
                McpSchemas.number("writeAmplification", false),
                McpSchemas.number("sloP99Ms", false));
    }

    @Override
    public McpResult call(McpRequest request) {
        try {
            long expectedQps = num(request.arguments().get("expectedQps")).longValue();
            double writeRatio = request.arguments().containsKey("writeRatio")
                    ? num(request.arguments().get("writeRatio")).doubleValue() : 0.3;
            double writeAmp = request.arguments().containsKey("writeAmplification")
                    ? num(request.arguments().get("writeAmplification")).doubleValue() : 1.5;
            long sloP99Ms = request.arguments().containsKey("sloP99Ms")
                    ? num(request.arguments().get("sloP99Ms")).longValue() : DEFAULT_SLO_P99_MS;
            PolicyAdvisor.Suggestion suggestion = PolicyAdvisor.suggest(
                    expectedQps, writeRatio, writeAmp, sloP99Ms);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("policy", suggestion.policy());
            out.put("rationale", suggestion.rationale());
            out.put("requiredDbQps", suggestion.requiredDbQps());
            return McpResult.ok(out);
        } catch (RuntimeException e) {
            return McpResult.error("MCP.INVALID_ARGUMENT", e.getMessage());
        }
    }

    private static Number num(Object value) {
        if (!(value instanceof Number n)) {
            throw new IllegalArgumentException("expected numeric value");
        }
        return n;
    }
}
