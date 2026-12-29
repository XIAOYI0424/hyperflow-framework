package io.github.xiaoyi0424.hyperflow.stability.cache;

import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResilientCacheTest {

    @Test
    void degradesToLoaderWhenCacheFails() {
        FlakyCache cache = new FlakyCache();
        ResilientCache rc = new ResilientCache(cache, 60, 5);
        AtomicInteger loaderCalls = new AtomicInteger();

        assertEquals("v1", rc.getOrLoad("k", () -> {
            loaderCalls.incrementAndGet();
            return "v1";
        }));
        assertEquals(0, cache.hits(), "首次未命中回源写缓存");
        assertEquals("v1", rc.getOrLoad("k", () -> {
            loaderCalls.incrementAndGet();
            return "v2";
        }));
        assertEquals(1, loaderCalls.get(), "命中缓存不回源");
        assertEquals(1, cache.hits());

        cache.setDown(true);
        assertEquals("v3", rc.getOrLoad("k2", () -> {
            loaderCalls.incrementAndGet();
            return "v3";
        }), "缓存宕机降级直连加载器");
        assertEquals(1, rc.fallbackCount());
    }

    @Test
    void nullSentinelPreventsPenetration() {
        FlakyCache cache = new FlakyCache();
        ResilientCache rc = new ResilientCache(cache, 60, 0);
        AtomicInteger loaderCalls = new AtomicInteger();

        assertNull(rc.getOrLoad("missing", () -> { loaderCalls.incrementAndGet(); return null; }));
        assertNull(rc.getOrLoad("missing", () -> { loaderCalls.incrementAndGet(); return "should-not-load"; }));
        assertEquals(1, loaderCalls.get(), "空值哨兵防穿透");
    }

    @Test
    void concurrentMissLoadsOnlyOnce() throws Exception {
        FlakyCache cache = new FlakyCache();
        ResilientCache rc = new ResilientCache(cache, 60, 0);
        AtomicInteger loaderCalls = new AtomicInteger();
        int threads = 10;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    start.await();
                    return rc.getOrLoad("hot", () -> {
                        loaderCalls.incrementAndGet();
                        return "v";
                    });
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, loaderCalls.get(), "热点 key 击穿时仅回源一次");
    }

    private static final class FlakyCache implements CachePort {
        private final Map<String, Object> data = new ConcurrentHashMap<>();
        private boolean down = false;
        private final AtomicInteger hits = new AtomicInteger();

        void setDown(boolean down) {
            this.down = down;
        }

        int hits() {
            return hits.get();
        }

        @Override
        public Optional<Object> get(String key) {
            if (down) {
                throw new IllegalStateException("cache down");
            }
            Object v = data.get(key);
            if (v != null) {
                hits.incrementAndGet();
            }
            return Optional.ofNullable(v);
        }

        @Override
        public void put(String key, Object value, long ttlSeconds) {
            if (down) {
                throw new IllegalStateException("cache down");
            }
            data.put(key, value);
        }

        @Override
        public void evict(String key) {
            data.remove(key);
        }
    }
}
