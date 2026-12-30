package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;

import java.util.Map;

/**
 * MCP 工具调用请求：携带已认证的调用者身份与业务上下文。
 *
 * <p>身份必须由宿主认证层注入，禁止从 MCP 客户端参数中自行声明，
 * 否则 AI/Agent 可伪造权限绕底座治理。
 */
public record McpRequest(
        String tool,
        Map<String, Object> arguments,
        Identity identity,
        BizContext context) {

    public McpRequest {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
