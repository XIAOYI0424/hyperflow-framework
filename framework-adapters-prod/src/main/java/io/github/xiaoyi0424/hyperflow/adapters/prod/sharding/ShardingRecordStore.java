package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 补齐阶段 L · 分库分表路由内核（ShardingSphere 等价能力的纯 JDK 实现）：
 * 按主键哈希把单条记录路由到对应分片（写/读/改/删一致路由），
 * {@code findAll} 广播全部分片后合并，维持与单库一致的接口契约。
 *
 * <p>真实场景下每个分片可为独立物理库（经 {@code JdbcRecordStore} 绑定各自 DataSource）。
 */
public final class ShardingRecordStore implements RecordStorePort {
    private final List<RecordStorePort> shards;

    public ShardingRecordStore(List<RecordStorePort> shards) {
        Objects.requireNonNull(shards, "shards");
        if (shards.isEmpty()) {
            throw new IllegalArgumentException("At least one shard is required");
        }
        this.shards = List.copyOf(shards);
    }

    /** 主键哈希取模路由：同 ID 的读写改删永远落在同一分片。 */
    RecordStorePort route(String id) {
        return shards.get(Math.floorMod(id.hashCode(), shards.size()));
    }

    public List<RecordStorePort> shards() {
        return shards;
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        route(id).insert(model, id, record);
    }

    @Override
    public java.util.Optional<Map<String, Object>> findById(String model, String id) {
        return route(id).findById(model, id);
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        // 广播合并：路由一致性保证同一 ID 只存在于一个分片，按分片顺序拼接即可
        List<Map<String, Object>> merged = new ArrayList<>();
        for (RecordStorePort shard : shards) {
            merged.addAll(shard.findAll(model));
        }
        return List.copyOf(merged);
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        route(id).update(model, id, record);
    }

    @Override
    public void delete(String model, String id) {
        route(id).delete(model, id);
    }
}
