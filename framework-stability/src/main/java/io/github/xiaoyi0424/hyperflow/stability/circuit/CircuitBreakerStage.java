package io.github.xiaoyi0424.hyperflow.stability.circuit;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;

import java.util.function.Function;

/**
 * P1 · 三态熔断器（Closed → Open → HalfOpen）+ Fallback 降级。
 *
 * <p>按失败率触发熔断；Open 期间直接走 Fallback 快速失败，保护下游；
 * 冷却窗口后进入 HalfOpen 放行探测请求，成功则恢复 Closed，失败则退回 Open。
 */
public final class CircuitBreakerStage implements StabilityStage {
    private final int failureThreshold;
    private final long openWindowMs;
    private final Function<Exception, ?> fallback;
    private final int order;

    private State state = State.CLOSED;
    private int failures = 0;
    private long openedAt = 0;

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    public CircuitBreakerStage(int failureThreshold, long openWindowMs,
                               Function<Exception, ?> fallback, int order) {
        if (failureThreshold < 1 || openWindowMs < 0) {
            throw new IllegalArgumentException("invalid circuit breaker config");
        }
        this.failureThreshold = failureThreshold;
        this.openWindowMs = openWindowMs;
        this.fallback = fallback;
        this.order = order;
    }

    public State state() {
        return state;
    }

    @Override
    public String name() {
        return "circuitBreaker";
    }

    @Override
    public int order() {
        return order;
    }

    @SuppressWarnings("unchecked")
    @Override
    public synchronized <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        if (state == State.OPEN) {
            if (System.nanoTime() - openedAt >= openWindowMs * 1_000_000L) {
                state = State.HALF_OPEN;
            } else {
                return fallbackOrThrow(null);
            }
        }
        boolean halfOpen = state == State.HALF_OPEN;
        try {
            R result = next.proceed(command, context);
            onSuccess(halfOpen);
            return result;
        } catch (Exception e) {
            onFailure(halfOpen);
            return fallbackOrThrow(e);
        }
    }

    private void onSuccess(boolean halfOpen) {
        if (halfOpen || state == State.HALF_OPEN) {
            state = State.CLOSED;
        }
        failures = 0;
    }

    private void onFailure(boolean halfOpen) {
        failures++;
        if (halfOpen || failures >= failureThreshold) {
            state = State.OPEN;
            openedAt = System.nanoTime();
        }
    }

    @SuppressWarnings("unchecked")
    private <R> R fallbackOrThrow(Exception e) {
        if (fallback != null) {
            return (R) fallback.apply(e);
        }
        throw new BizException(StabilityErrorCode.CIRCUIT_OPEN);
    }
}
