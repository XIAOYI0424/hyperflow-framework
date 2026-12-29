package io.github.xiaoyi0424.hyperflow.stability.idempotency;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * P2 · 幂等阶段：以业务唯一键去重，保证重复请求不重复执行业务。
 * 贯穿受理与消费，用去重表（此处为内存实现，可换持久化）记录已处理结果。
 */
public final class IdempotencyStage implements StabilityStage {
    private final Function<BizContext, String> keyExtractor;
    private final Map<String, Object> dedupTable = new ConcurrentHashMap<>();
    private final Map<String, Object> keyLocks = new ConcurrentHashMap<>();
    private final int order;

    public IdempotencyStage(Function<BizContext, String> keyExtractor, int order) {
        this.keyExtractor = keyExtractor;
        this.order = order;
    }

    /** 默认以请求 ID 作为幂等键。 */
    public static IdempotencyStage byRequestId(int order) {
        return new IdempotencyStage(BizContext::requestId, order);
    }

    @Override
    public String name() {
        return "idempotency";
    }

    @Override
    public int order() {
        return order;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        String key = keyExtractor.apply(context);
        if (key == null || key.isBlank()) {
            return next.proceed(command, context);
        }
        String composite = context.tenantId() + ":" + key;
        synchronized (keyLocks.computeIfAbsent(composite, k -> new Object())) {
            Object existing = dedupTable.get(composite);
            if (existing != null) {
                return (R) existing;
            }
            R result = next.proceed(command, context);
            if (result != null) {
                dedupTable.putIfAbsent(composite, result);
            }
            return result;
        }
    }

    public int dedupSize() {
        return dedupTable.size();
    }
}
