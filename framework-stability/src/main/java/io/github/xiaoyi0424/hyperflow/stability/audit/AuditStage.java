package io.github.xiaoyi0424.hyperflow.stability.audit;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.observability.AuditSink;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;

import java.util.LinkedHashMap;
import java.util.Map;

/** 全链路审计留痕：记录动作、租户、用户、链路、耗时与结果，业务代码零感知。 */
public final class AuditStage implements StabilityStage {
    private final String actionName;
    private final AuditSink sink;
    private final int order;

    public AuditStage(String actionName, AuditSink sink, int order) {
        this.actionName = actionName;
        this.sink = sink;
        this.order = order;
    }

    @Override
    public String name() {
        return "audit";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        long start = System.nanoTime();
        String outcome = "OK";
        try {
            return next.proceed(command, context);
        } catch (RuntimeException e) {
            outcome = "ERROR:" + e.getClass().getSimpleName();
            throw e;
        } finally {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("action", actionName);
            event.put("tenantId", normalize(context.tenantId()));
            event.put("userId", normalize(context.userId()));
            event.put("traceId", normalize(context.traceId()));
            event.put("requestId", normalize(context.requestId()));
            event.put("outcome", outcome);
            event.put("durationMs", (System.nanoTime() - start) / 1_000_000L);
            sink.record(event);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value;
    }
}
