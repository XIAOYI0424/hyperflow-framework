package io.github.xiaoyi0424.hyperflow.stability.trace;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.observability.TraceSink;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;

/**
 * 阶段 A · 链路追踪阶段：把 TraceRecorder 接入 StabilityPipeline，
 * 记录每个动作的 traceId、耗时与错误状态，使阶段 10 的追踪内核真正在主链路生效。
 */
public final class TraceStage implements StabilityStage {
    private final TraceSink traceSink;
    private final int order;

    public TraceStage(TraceSink traceSink, int order) {
        this.traceSink = traceSink;
        this.order = order;
    }

    @Override
    public String name() {
        return "trace";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        long start = System.nanoTime();
        boolean error = false;
        try {
            return next.proceed(command, context);
        } catch (RuntimeException e) {
            error = true;
            throw e;
        } finally {
            String traceId = context.traceId() == null ? "" : context.traceId();
            String spanName = command == null ? "pipeline" : command.getClass().getSimpleName();
            traceSink.record(spanName, traceId, System.nanoTime() - start, error);
        }
    }
}
