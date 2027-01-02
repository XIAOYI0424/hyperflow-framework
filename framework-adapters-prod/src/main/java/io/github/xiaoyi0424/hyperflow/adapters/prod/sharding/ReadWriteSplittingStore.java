package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 补齐阶段 L · 读写分离内核：写（insert/update/delete）固定走主库，
 * 读（findById/findAll）按轮询在主库与从库间分发，支撑读多写少场景的水平扩展。
 *
 * <p>主从数据一致性由底层库的主从复制负责（如 MySQL 主从 / ShardingSphere 副本）；
 * 测试场景可让主从指向同一物理库以仅验证路由逻辑。
 */
public final class ReadWriteSplittingStore implements RecordStorePort {
    private final RecordStorePort primary;
    private final List<RecordStorePort> replicas;
    private final AtomicInteger readCursor = new AtomicInteger();

    public ReadWriteSplittingStore(RecordStorePort primary, List<RecordStorePort> replicas) {
        this.primary = Objects.requireNonNull(primary, "primary");
        this.replicas = replicas == null ? List.of() : List.copyOf(replicas);
    }

    /** 轮询选择读节点：replicas 为空时读始终走主库。 */
    RecordStorePort nextRead() {
        int total = replicas.size() + 1;
        int index = Math.floorMod(readCursor.getAndIncrement(), total);
        return index == replicas.size() ? primary : replicas.get(index);
    }

    public RecordStorePort primary() {
        return primary;
    }

    public List<RecordStorePort> replicas() {
        return replicas;
    }

    int readDistributionCursor() {
        return readCursor.get();
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        primary.insert(model, id, record);
    }

    @Override
    public java.util.Optional<Map<String, Object>> findById(String model, String id) {
        return nextRead().findById(model, id);
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        return nextRead().findAll(model);
    }

    /** 查询下推（阶段 AQ）：过滤+排序路由到当前读节点（主或从）；不支持时回退 findAll+内存过滤。 */
    @Override
    public List<Map<String, Object>> find(String model, io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery query) {
        Objects.requireNonNull(query, "query");
        RecordStorePort node = nextRead();
        try {
            return node.find(model, query);
        } catch (UnsupportedOperationException fallback) {
            List<Map<String, Object>> out = new java.util.ArrayList<>();
            for (Map<String, Object> rec : node.findAll(model)) {
                if (query.matches(rec)) {
                    out.add(rec);
                }
            }
            if (!query.orders().isEmpty()) {
                out.sort(query.sortComparator());
            }
            return List.copyOf(out);
        }
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        primary.update(model, id, record);
    }

    @Override
    public void delete(String model, String id) {
        primary.delete(model, id);
    }

    /** 版本号/CAS/批量写属于写侧状态，统一走主库，避免从库复制延迟造成误判。 */
    @Override
    public long versionOf(String model, String id) {
        return primary.versionOf(model, id);
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        return primary.casUpdate(model, id, expectedVersion, record);
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        primary.batch(operations);
    }
}
