package io.github.xiaoyi0424.hyperflow.adapters.prod.redis;

import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;

import java.io.IOException;
import java.util.Optional;

/**
 * 补齐阶段 K · Redis 缓存适配器（{@link CachePort} SPI 的真实协议实现）：
 * 通过 RESP 协议直接与 Redis 通信（GET/SETEX/DEL/PING），零第三方客户端依赖。
 *
 * <p>故障语义：Redis 不可达时抛出运行时异常，由 {@code ResilientCache} 捕获后
 * 降级直连 DB，业务代码零改动（与阶段 2 缓存降级策略衔接）。
 */
public final class RedisCachePort implements CachePort, AutoCloseable {
    private final RespClient client;

    public RedisCachePort(RespClient client) {
        this.client = client;
    }

    public RedisCachePort(String host, int port, int timeoutMs) throws IOException {
        this(new RespClient(host, port, timeoutMs));
    }

    /** 健康探针：PING/PONG。 */
    public boolean ping() {
        try {
            return "PONG".equals(client.sendCommand("PING"));
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Optional<Object> get(String key) {
        try {
            Object reply = client.sendCommand("GET", key);
            return Optional.ofNullable(reply);
        } catch (IOException e) {
            throw new IllegalStateException("Redis GET failed: " + key, e);
        }
    }

    @Override
    public void put(String key, Object value, long ttlSeconds) {
        try {
            String payload = String.valueOf(value);
            if (ttlSeconds > 0) {
                client.sendCommand("SETEX", key, String.valueOf(ttlSeconds), payload);
            } else {
                client.sendCommand("SET", key, payload);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Redis SET failed: " + key, e);
        }
    }

    @Override
    public void evict(String key) {
        try {
            client.sendCommand("DEL", key);
        } catch (IOException e) {
            throw new IllegalStateException("Redis DEL failed: " + key, e);
        }
    }

    @Override
    public void close() throws IOException {
        client.close();
    }
}
