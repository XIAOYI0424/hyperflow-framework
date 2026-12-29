package io.github.xiaoyi0424.hyperflow.stability.cache;

import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 可降级缓存装饰器：缓存故障时自动降级直连 DB，并防穿透/击穿/雪崩。
 *
 * <p>- 降级：CachePort 抛异常时回退底层加载器，业务代码零改动；
 * <p>- 防穿透：空值哨兵缓存；
 * <p>- 防击穿：按 key 互斥锁，热点仅回源一次；
 * <p>- 防雪崩：TTL 随机抖动，避免同一时刻集体失效。
 */
public final class ResilientCache {
    private static final String NULL_SENTINEL = "__NULL__";
    private final CachePort cache;
    private final long baseTtlSec;
    private final int jitterSec;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private final AtomicInteger fallbackCount = new AtomicInteger();

    public ResilientCache(CachePort cache, long baseTtlSec, int jitterSec) {
        this.cache = cache;
        this.baseTtlSec = baseTtlSec;
        this.jitterSec = jitterSec;
    }

    public int fallbackCount() {
        return fallbackCount.get();
    }

    public Object getOrLoad(String key, Supplier<Object> loader) {
        try {
            Optional<Object> cached = cache.get(key);
            if (cached.isPresent()) {
                String v = String.valueOf(cached.get());
                return NULL_SENTINEL.equals(v) ? null : cached.get();
            }
        } catch (RuntimeException e) {
            fallbackCount.incrementAndGet();
            return loader.get(); // 缓存宕机降级直连 DB
        }
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            try {
                Optional<Object> cached = cache.get(key);
                if (cached.isPresent()) {
                    String v = String.valueOf(cached.get());
                    return NULL_SENTINEL.equals(v) ? null : cached.get();
                }
            } catch (RuntimeException ignored) {
                fallbackCount.incrementAndGet();
                return loader.get();
            }
            Object value = loader.get();
            try {
                long ttl = baseTtlSec + (jitterSec > 0 ? (long) (Math.random() * jitterSec) : 0);
                cache.put(key, value == null ? NULL_SENTINEL : value, ttl);
            } catch (RuntimeException e) {
                fallbackCount.incrementAndGet();
            }
            return value;
        }
    }

    public void invalidate(String key) {
        try {
            cache.evict(key);
        } catch (RuntimeException e) {
            fallbackCount.incrementAndGet();
        }
    }
}
