package io.github.xiaoyi0424.hyperflow.adapters.http;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程级令牌桶全局限流器（补齐阶段 AU）：全部 HTTP 端点共享一个桶——
 * 以 {@code permitsPerSecond} 匀速补充令牌、桶容量允许小突发，超限直接拒绝（429）。
 * 与每用户名登录限流（{@code LoginRateLimiter}）、租户舱壁互补：
 * 全局限流兜底整体流量洪峰，防止单实例被打满。
 *
 * <p>纯 JDK、线程安全；拒绝计数经 {@link #rejectedCount()} 暴露（/metrics 附加段）。
 */
public final class GlobalRateLimiter {
    private final double permitsPerSecond;
    private final double capacity;
    private final Object lock = new Object();
    private double tokens;
    private long lastRefillNanos;
    private final AtomicLong rejected = new AtomicLong();

    /**
     * @param permitsPerSecond 每秒补充令牌数（稳态 QPS 上限）
     * @param capacity         桶容量（允许的瞬时突发量）
     */
    public GlobalRateLimiter(double permitsPerSecond, double capacity) {
        if (permitsPerSecond <= 0 || capacity <= 0) {
            throw new IllegalArgumentException("permitsPerSecond and capacity must be > 0");
        }
        this.permitsPerSecond = permitsPerSecond;
        this.capacity = capacity;
        this.tokens = capacity;
    }

    /** 尝试获取一个令牌：成功返回 true；失败计入拒绝计数。 */
    public boolean tryAcquire() {
        synchronized (lock) {
            long now = System.nanoTime();
            if (lastRefillNanos == 0L) {
                lastRefillNanos = now;
                tokens = capacity;
            }
            double refill = (now - lastRefillNanos) / 1_000_000_000.0 * permitsPerSecond;
            tokens = Math.min(capacity, tokens + refill);
            lastRefillNanos = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            rejected.incrementAndGet();
            return false;
        }
    }

    /** 被拒绝的请求总数（监控用）。 */
    public long rejectedCount() {
        return rejected.get();
    }
}
