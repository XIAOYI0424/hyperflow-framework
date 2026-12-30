package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryPort;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpRequest;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpResult;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTool;

import java.util.List;
import java.util.Map;

/**
 * 受治理的数据查询：以调用者自身 BizContext 执行，数据权限与列级投影由底座强制注入。
 */
public final class RecordQueryTool implements McpTool {
    private final RecordQueryPort queryPort;

    public RecordQueryTool(RecordQueryPort queryPort) {
        this.queryPort = queryPort;
    }

    @Override
    public String name() {
        return "record.query";
    }

    @Override
    public String description() {
        return "Query records under the caller's own tenant, row and column permissions";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpSchemas.object(McpSchemas.string("model", true));
    }

    @Override
    public McpResult call(McpRequest request) {
        Object raw = request.arguments().get("model");
        if (raw == null || String.valueOf(raw).isBlank()) {
            return McpResult.error("MCP.INVALID_ARGUMENT", "model is required");
        }
        List<Map<String, Object>> records = queryPort.query(String.valueOf(raw), request.context());
        return McpResult.ok(Map.of("records", records));
    }
}
