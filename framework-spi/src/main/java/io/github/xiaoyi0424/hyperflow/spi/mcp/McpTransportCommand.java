package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;

/** MCP 传输层命令：使传输级请求与工具调用共享同一稳定性管道。 */
public record McpTransportCommand(String action) implements Command {
}
