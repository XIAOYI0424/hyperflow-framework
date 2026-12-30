package io.github.xiaoyi0424.hyperflow.spi.mcp;

import java.util.Map;

/**
 * MCP 工具结果：与 MCP 规范的 content / isError 语义对齐。
 * 结构化内容用于程序消费，文本内容用于模型与人工阅读。
 */
public record McpResult(boolean isError, String text, Map<String, Object> structuredContent) {

    public McpResult {
        text = text == null ? "" : text;
        structuredContent = structuredContent == null ? Map.of() : Map.copyOf(structuredContent);
    }

    public static McpResult ok(Map<String, Object> structured) {
        return new McpResult(false, "", structured);
    }

    public static McpResult ok(String text) {
        return new McpResult(false, text, Map.of());
    }

    public static McpResult error(String code, String message) {
        return new McpResult(true, code + ": " + message,
                Map.of("errorCode", code, "message", message));
    }
}
