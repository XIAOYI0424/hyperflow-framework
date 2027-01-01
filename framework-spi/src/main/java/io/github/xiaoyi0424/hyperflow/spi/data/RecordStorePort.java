package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 通用记录存储端口：自动 CRUD 引擎通过此端口访问数据，不感知具体数据库。
 * Outbound 适配器（内存 / JDBC / 分库分表）实现此契约。
 */
public interface RecordStorePort {
    void insert(String model, String id, Map<String, Object> record);

    Optional<Map<String, Object>> findById(String model, String id);

    List<Map<String, Object>> findAll(String model);

    void update(String model, String id, Map<String, Object> record);

    void delete(String model, String id);

    /**
     * 记录当前版本号：每次 insert 从 1 开始、每次 update/CAS 成功后自增。
     * 不支持的实现返回 {@code -1}；历史存量数据（无版本记录）视为 0。
     */
    default long versionOf(String model, String id) {
        return -1L;
    }

    /**
     * 乐观锁更新（CAS）：仅当当前版本号等于 {@code expectedVersion} 时写入新记录
     * 并将版本号 +1，返回是否成功；失败时原记录保持不变。
     * 不支持的实现返回 {@code false} 且不做任何修改。
     */
    default boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        return false;
    }

    /**
     * 存储层查询下推（补齐阶段 AJ）：按等值过滤条件返回候选记录（已排序，未分页）。
     * 下推仅是性能优化——治理（租户/行级权限、列级投影）仍由 CrudEngine 在候选集上
     * 统一执行，调用方不可借此越权。
     *
     * <p>不支持的实现抛出 {@link UnsupportedOperationException}，引擎自动回退
     * {@link #findAll} + 内存过滤。排序语义与 {@link RecordQuery} 一致：
     * 数值字段按数值比较，其余按字符串比较。
     */
    default List<Map<String, Object>> find(String model, RecordQuery query) {
        throw new UnsupportedOperationException("Query pushdown not supported by this store");
    }

    /**
     * 批量原子写（补齐阶段 AK · 事务语义）：操作列表作为整体提交，
     * 全部成功或全部不生效；中途失败时不保留部分结果。
     * 不支持的实现抛出 {@link UnsupportedOperationException}。
     */
    default void batch(List<RecordOperation> operations) {
        throw new UnsupportedOperationException("Atomic batch write not supported by this store");
    }
}
