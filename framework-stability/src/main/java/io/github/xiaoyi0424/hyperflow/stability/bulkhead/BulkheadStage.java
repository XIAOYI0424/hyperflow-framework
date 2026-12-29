package io.github.xiaoyi0424.hyperflow.stability.bulkhead;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * P0 · 舱壁隔离（Bulkhead）。
 *
 * <p>按业务线/租户分组限并发，使用有界等待 + 快速失败（tryAcquire），
 * 绝不使用无界队列堆积；某租户流量突刺只占满其自身信号量，
 * 不拖垮其他租户与核心链路。
 */
public final class BulkheadStage implements StabilityStage {
    private final BulkheadRegistry registry;
    private final Function<BizContext, String> groupKey;
    private final long maxWaitNanos;
    private final int order;

    public BulkheadStage(BulkheadRegistry registry, Function<BizContext, String> groupKey,
                         long maxWaitMs, int order) {
        this.registry = registry;
        this.groupKey = groupKey;
        this.maxWaitNanos = TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
        this.order = order;
    }

    /** 按租户分组，实现租户级故障隔离。 */
    public static BulkheadStage perTenant(BulkheadRegistry registry, long maxWaitMs, int order) {
        return new BulkheadStage(registry, BizContext::tenantId, maxWaitMs, order);
    }

    @Override
    public String name() {
        return "bulkhead";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        String group = groupKey.apply(context);
        Semaphore semaphore = registry.acquireSlot(group == null ? "default" : group);
        boolean acquired;
        try {
            acquired = semaphore.tryAcquire(maxWaitNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(StabilityErrorCode.BULKHEAD_FULL, e);
        }
        if (!acquired) {
            throw new BizException(StabilityErrorCode.BULKHEAD_FULL);
        }
        try {
            return next.proceed(command, context);
        } finally {
            semaphore.release();
        }
    }
}
