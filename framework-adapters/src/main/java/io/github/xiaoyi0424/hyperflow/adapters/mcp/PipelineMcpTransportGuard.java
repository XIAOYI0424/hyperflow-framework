package io.github.xiaoyi0424.hyperflow.adapters.mcp;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTransportCommand;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTransportGuard;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * 传输层守护宿主实现：把 MCP HTTP 请求接入与工具调用相同的 StabilityPipeline。
 */
public final class PipelineMcpTransportGuard implements McpTransportGuard {
    private final StabilityPipeline pipeline;

    public PipelineMcpTransportGuard(StabilityPipeline pipeline) {
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
    }

    @Override
    public <R> R guard(String action, BizContext context, Supplier<R> body) {
        // 传输层与工具层可能共用同一 StabilityPipeline；用独立命名空间隔离幂等键，
        // 避免 transport 级 String 结果与 tool 级 McpResult 结果在去重表中冲突。
        BizContext transportContext = new BizContext(
                context.tenantId(), context.userId(), context.traceId(),
                "transport:" + context.requestId(), context.attributes());
        return pipeline.execute(new McpTransportCommand(action), transportContext,
                (cmd, ctx) -> body.get());
    }
}
