package io.github.xiaoyi0424.hyperflow.stability.timeout;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * P0 · 全链路超时预算传递（Timeout Budget）。
 *
 * <p>入口按预算计算绝对 deadline（纳秒）并写入 BizContext.attributes，
 * 沿调用链向下游传递；下游取 min(现有 deadline, 自身预算) 实现预算递减，
 * 保证「下游超时必然早于上游剩余预算」。预算耗尽即快速失败。
 */
public final class TimeoutStage implements StabilityStage {
    public static final String DEADLINE_KEY = "hf.deadline.nanos";

    private final long budgetNanos;
    private final int order;

    public TimeoutStage(long budget, TimeUnit unit, int order) {
        if (budget <= 0) {
            throw new IllegalArgumentException("budget must be positive");
        }
        this.budgetNanos = unit.toNanos(budget);
        this.order = order;
    }

    @Override
    public String name() {
        return "timeout";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        long now = System.nanoTime();
        long existing = deadlineOf(context);
        long deadline = existing == Long.MAX_VALUE
                ? now + budgetNanos
                : Math.min(existing, now + budgetNanos);
        if (deadline - now <= 0) {
            throw new BizException(StabilityErrorCode.TIMEOUT);
        }
        BizContext bounded = withDeadline(context, deadline);
        R result = next.proceed(command, bounded);
        if (System.nanoTime() > deadline) {
            throw new BizException(StabilityErrorCode.TIMEOUT);
        }
        return result;
    }

    public static long deadlineOf(BizContext context) {
        String value = context.attributes().get(DEADLINE_KEY);
        return value == null ? Long.MAX_VALUE : Long.parseLong(value);
    }

    private static BizContext withDeadline(BizContext context, long deadline) {
        Map<String, String> attrs = new HashMap<>(context.attributes());
        attrs.put(DEADLINE_KEY, Long.toString(deadline));
        return new BizContext(context.tenantId(), context.userId(), context.traceId(),
                context.requestId(), attrs);
    }
}
