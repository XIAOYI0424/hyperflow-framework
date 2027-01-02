package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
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
    private int shardIndex(String id) {
        return Math.floorMod(id.hashCode(), shards.size());
    }

    RecordStorePort route(String id) {
        return shards.get(shardIndex(id));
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

    /**
     * 查询下推（阶段 AQ）：广播到全部分片（各分片已按 RecordQuery 语义过滤+排序），
     * 合并后按同一语义全局重排。候选集仍为"已过滤已排序、未分页"，
     * 分页由引擎在权限复核后执行（治理不搬家）。
     * 任一分片不支持 find 时回退 findAll 广播 + 内存过滤（与引擎回退语义一致）。
     */
    @Override
    public List<Map<String, Object>> find(String model, io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery query) {
        Objects.requireNonNull(query, "query");
        List<Map<String, Object>> merged = new ArrayList<>();
        for (RecordStorePort shard : shards) {
            try {
                merged.addAll(shard.find(model, query));
            } catch (UnsupportedOperationException fallback) {
                for (Map<String, Object> rec : shard.findAll(model)) {
                    if (query.matches(rec)) {
                        merged.add(rec);
                    }
                }
            }
        }
        if (!query.orders().isEmpty()) {
            merged.sort(query.sortComparator());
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

    @Override
    public long versionOf(String model, String id) {
        return route(id).versionOf(model, id);
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        return route(id).casUpdate(model, id, expectedVersion, record);
    }

    /**
     * 批量原子写：同一分片内委托该分片保持原子性；跨分片需分布式事务，
     * 这里显式拒绝，避免静默部分提交。
     */
    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        int target = shardIndex(operations.get(0).id());
        for (RecordOperation op : operations) {
            if (shardIndex(op.id()) != target) {
                throw new UnsupportedOperationException(
                        "Cross-shard atomic batch is not supported; split operations by shard");
            }
        }
        shards.get(target).batch(operations);
    }
}
