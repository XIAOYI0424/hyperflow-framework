package io.github.xiaoyi0424.hyperflow.spi.mcp;

import java.util.Map;

/**
 * MCP 工具 SPI：工具实现只描述能力与安全输入契约，
 * 权限校验、审计、稳定性管道与 Outbox 由 McpGovernance 统一强制，
 * 工具自身不得自行绕过治理。
 */
public interface McpTool {
    String name();

    String description();

    /** JSON Schema（对象类型），供 MCP tools/list 暴露给模型。 */
    Map<String, Object> inputSchema();

    McpResult call(McpRequest request);
}
