package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

import java.util.function.Supplier;

/**
 * MCP 传输层守护 SPI：宿主用 StabilityPipeline 实现，
 * 保证 initialize / tools/list / tools/call 等传输请求也受超时/舱壁/限流保护。
 */
public interface McpTransportGuard {
    <R> R guard(String action, BizContext context, Supplier<R> body);
}
