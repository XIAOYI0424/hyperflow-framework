package io.github.xiaoyi0424.hyperflow.spi.cache;

import java.util.Optional;

/**
 * 缓存输出端口：业务与框架通过此接口使用缓存，不感知具体实现。
 * 实现应支持故障降级（异常可被上层捕获并回退直连存储）。
 */
public interface CachePort {
    Optional<Object> get(String key);

    void put(String key, Object value, long ttlSeconds);

    void evict(String key);
}
