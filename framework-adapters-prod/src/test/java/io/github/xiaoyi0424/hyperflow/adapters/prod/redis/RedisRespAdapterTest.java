package io.github.xiaoyi0424.hyperflow.adapters.prod.redis;

import io.github.xiaoyi0424.hyperflow.adapters.prod.ProductionAdapterBootstrap;
import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 K 验收：Redis RESP 客户端与 CachePort 适配器（真实协议 + fail-closed）。 */
class RedisRespAdapterTest {

    private FakeRespServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void respClientSpeaksRealProtocolAndRoundTrips() throws Exception {
        server = FakeRespServer.start();
        try (RespClient client = new RespClient("127.0.0.1", server.port(), 2000)) {
            assertEquals("PONG", client.sendCommand("PING"));
            assertEquals("OK", client.sendCommand("SET", "hf:key", "value-1"));
            assertEquals("value-1", client.sendCommand("GET", "hf:key"));
            assertEquals(1L, client.sendCommand("DEL", "hf:key"));
            assertNull(client.sendCommand("GET", "hf:key"));
            assertThrows(RespClient.RedisProtocolError.class, () -> client.sendCommand("UNKNOWN", "x"));
            assertThrows(RespClient.RedisProtocolError.class, () -> client.sendCommand("SET", "k"),
                    "参数数量错误返回 -ERR（与真实 Redis 语义一致）");
        }
    }

    @Test
    void redisCachePortImplementsCachePortContract() throws Exception {
        server = FakeRespServer.start();
        try (RedisCachePort cache = new RedisCachePort("127.0.0.1", server.port(), 2000)) {
            assertTrue(cache.ping(), "健康探针 PING/PONG");

            cache.put("hf:order:1", "cached-value", 60);
            assertEquals(Optional.of("cached-value"), cache.get("hf:order:1"));

            cache.put("hf:order:2", "no-ttl-value", 0);
            assertEquals(Optional.of("no-ttl-value"), cache.get("hf:order:2"));

            cache.evict("hf:order:2");
            assertEquals(Optional.empty(), cache.get("hf:order:2"));
        }
    }

    @Test
    void cachePortFailsClosedWhenRedisGoesDown() throws Exception {
        server = FakeRespServer.start();
        RedisCachePort cache = new RedisCachePort("127.0.0.1", server.port(), 2000);
        cache.put("hf:key", "v", 60);
        server.close(); // Redis 宕机
        assertThrows(IllegalStateException.class, () -> cache.get("hf:key"),
                "Redis 不可达时抛出异常，由 ResilientCache 降级直连 DB");
        assertThrows(IllegalStateException.class, () -> cache.put("hf:key2", "v2", 60));
        assertFalse(cache.ping());

        // ResilientCache 消费该异常完成降级（阶段 2 缓解策略衔接）
        io.github.xiaoyi0424.hyperflow.stability.cache.ResilientCache resilient =
                new io.github.xiaoyi0424.hyperflow.stability.cache.ResilientCache(cache, 60, 0);
        assertEquals("from-db", resilient.getOrLoad("k3", () -> "from-db"),
                "缓存宕机后业务零改动降级");
        assertEquals(1, resilient.fallbackCount());
        cache.close();
    }

    @Test
    void cacheProbeBindsIntoProductionBootstrap() throws Exception {
        server = FakeRespServer.start();
        RedisCachePort cache = new RedisCachePort("127.0.0.1", server.port(), 2000);
        ProductionAdapterBootstrap bootstrap = new ProductionAdapterBootstrap();
        assertFalse(bootstrap.allHealthy(), "默认 fail-closed");

        bootstrap.bindProbe("cache", cache::ping);
        @SuppressWarnings("unchecked")
        Map<String, Object> adapters = (Map<String, Object>) bootstrap.healthSnapshot().get("adapters");
        @SuppressWarnings("unchecked")
        Map<String, Object> cacheHealth = (Map<String, Object>) adapters.get("cache");
        assertEquals(Boolean.TRUE, cacheHealth.get("healthy"), "Redis 探针就绪");
        assertFalse(bootstrap.allHealthy(), "其余端口探针仍 fail-closed");

        // Redis 宕机 → 探针转 false，实例不计入就绪容量
        server.close();
        server = null;
        @SuppressWarnings("unchecked")
        Map<String, Object> down = (Map<String, Object>)
                ((Map<String, Object>) bootstrap.healthSnapshot().get("adapters")).get("cache");
        assertEquals(Boolean.FALSE, down.get("healthy"));
        cache.close();
    }
}
