package io.github.xiaoyi0424.hyperflow.adapters.cache;

import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 内存缓存适配器（MVP）；可替换为 Redis 适配器而不改内核。支持故障注入。 */
public final class InMemoryCachePort implements CachePort {
    private final Map<String, Entry> data = new ConcurrentHashMap<>();
    private volatile boolean down = false;

    public void setDown(boolean down) {
        this.down = down;
    }

    @Override
    public Optional<Object> get(String key) {
        if (down) {
            throw new IllegalStateException("Cache unavailable");
        }
        Entry e = data.get(key);
        if (e == null) {
            return Optional.empty();
        }
        if (System.nanoTime() > e.expireAt) {
            data.remove(key);
            return Optional.empty();
        }
        return Optional.of(e.value);
    }

    @Override
    public void put(String key, Object value, long ttlSeconds) {
        if (down) {
            throw new IllegalStateException("Cache unavailable");
        }
        data.put(key, new Entry(value, System.nanoTime() + ttlSeconds * 1_000_000_000L));
    }

    @Override
    public void evict(String key) {
        if (down) {
            throw new IllegalStateException("Cache unavailable");
        }
        data.remove(key);
    }

    private record Entry(Object value, long expireAt) {
    }
}
