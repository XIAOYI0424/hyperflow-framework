package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;

import java.util.Map;

/** MCP 工具调用命令：作为统一稳定性管道的输入，使每次工具调用都携带可审计的动作名。 */
public record McpToolCommand(String tool, Map<String, Object> arguments) implements Command {
    public McpToolCommand {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
