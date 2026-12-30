package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;

/**
 * MCP 传输契约：只接收宿主认证后的 Identity 与 BizContext，
 * 禁止从客户端报文自行解析权限或身份。
 */
public interface McpTransport {
    String handleRaw(String rawJson, Identity identity, BizContext context);

    int port();

    void stop();
}
