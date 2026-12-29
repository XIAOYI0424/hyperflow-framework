package io.github.xiaoyi0424.hyperflow.stability.ratelimit;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;

import java.util.concurrent.ConcurrentHashMap;

/**
 * P1 · 令牌桶限流 + Warm Up 预热 + 有界容量（快速失败，绝不无界排队）。
 *
 * <p>按分组键（默认租户）独立维护令牌桶；冷启动时按预热因子逐步提升可用速率，
 * 防止冷启动流量突刺打垮依赖。令牌不足立即快速失败。
 */
public final class RateLimitStage implements StabilityStage {
    private final double stableQps;
    private final int warmUpFactor;
    private final long warmUpWindowMs;
    private final int order;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimitStage(double stableQps, int warmUpFactor, long warmUpWindowMs, int order) {
        if (stableQps <= 0 || warmUpFactor < 1 || warmUpWindowMs < 0) {
            throw new IllegalArgumentException("invalid rate limit config");
        }
        this.stableQps = stableQps;
        this.warmUpFactor = warmUpFactor;
        this.warmUpWindowMs = warmUpWindowMs;
        this.order = order;
    }

    @Override
    public String name() {
        return "rateLimit";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        String key = context.tenantId() == null ? "default" : context.tenantId();
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket());
        if (!bucket.tryAcquire()) {
            throw new BizException(StabilityErrorCode.RATE_LIMITED);
        }
        return next.proceed(command, context);
    }

    private final class Bucket {
        private final long createdAt = System.nanoTime();
        private double tokens = initialCapacity();
        private long lastRefill = createdAt;

        private double initialCapacity() {
            return warmUpFactor > 1 && warmUpWindowMs > 0
                    ? Math.max(1.0, stableQps / warmUpFactor)
                    : stableQps;
        }

        synchronized boolean tryAcquire() {
            long now = System.nanoTime();
            double qps = currentQps(now);
            double elapsedSec = (now - lastRefill) / 1_000_000_000.0;
            tokens = Math.min(qps, tokens + elapsedSec * qps);
            lastRefill = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }

        private double currentQps(long now) {
            long warmUpMs = (now - createdAt) / 1_000_000L;
            if (warmUpWindowMs <= 0 || warmUpMs >= warmUpWindowMs) {
                return stableQps;
            }
            double ratio = (double) warmUpMs / warmUpWindowMs;
            double factor = warmUpFactor - (warmUpFactor - 1) * ratio;
            return Math.max(1.0, stableQps / factor);
        }
    }
}
