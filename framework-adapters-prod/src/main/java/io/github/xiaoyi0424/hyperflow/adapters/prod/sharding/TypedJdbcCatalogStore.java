package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 补齐阶段 AQ · 多模型类型化列存储注册中心：一个实例承载多个
 * {@link ExecutionPlan}（每个模型一张真实类型化列表），并按 {@code model}
 * 参数（表名或模型名均可）路由到对应单模型 {@link TypedJdbcRecordStore}。
 *
 * <p>作为分片节点接入 {@link ShardingRecordStore}（按主键哈希路由）与
 * {@link ReadWriteSplittingStore}（主写从读）时，每个分片/节点即可承载全部模型。
 * 查询下推（WHERE + ORDER BY 真实 SQL，见阶段 AO）按模型透传；
 * 未知模型 fail-closed 拒绝。
 *
 * <p>补齐阶段 AS · 批量原子写：跨模型 batch 复用<b>同一连接</b>
 * （所有注册模型共享 catalog 的 {@code DataSource}，同一物理库），
 * 逐操作路由到对应模型后 commit/rollback——任一操作失败整批回滚，
 * 版本表随记录同事务维护。
 */
public final class TypedJdbcCatalogStore implements RecordStorePort {
    private final javax.sql.DataSource dataSource;
    private final Map<String, TypedJdbcRecordStore> byTable = new ConcurrentHashMap<>();
    private final Map<String, TypedJdbcRecordStore> byModelName = new ConcurrentHashMap<>();

    public TypedJdbcCatalogStore(javax.sql.DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** 注册模型（编译计划）：立即建表/建版本表（幂等），返回自身以便链式注册。 */
    public TypedJdbcCatalogStore register(ExecutionPlan plan) {
        Objects.requireNonNull(plan, "plan");
        TypedJdbcRecordStore store = new TypedJdbcRecordStore(dataSource, plan);
        byTable.put(plan.tableName(), store);
        byModelName.put(plan.modelName(), store);
        return this;
    }

    public TypedJdbcCatalogStore register(Iterable<ExecutionPlan> plans) {
        for (ExecutionPlan plan : plans) {
            register(plan);
        }
        return this;
    }

    /** 已注册模型数（监控/管理用）。 */
    public int modelCount() {
        return byTable.size();
    }

    /** 按 model 参数（表名或模型名）路由；未知模型 fail-closed。 */
    private TypedJdbcRecordStore route(String model) {
        TypedJdbcRecordStore store = byTable.get(model);
        if (store == null) {
            store = byModelName.get(model);
        }
        if (store == null) {
            throw new IllegalArgumentException("Unknown model table: " + model);
        }
        return store;
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        route(model).insert(model, id, record);
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        return route(model).findById(model, id);
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        return route(model).findAll(model);
    }

    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        return route(model).find(model, query);
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        route(model).update(model, id, record);
    }

    @Override
    public void delete(String model, String id) {
        route(model).delete(model, id);
    }

    @Override
    public long versionOf(String model, String id) {
        return route(model).versionOf(model, id);
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        return route(model).casUpdate(model, id, expectedVersion, record);
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        // 预检路由：未知模型 fail-closed，不动任何数据
        for (RecordOperation op : operations) {
            route(op.model());
        }
        try (java.sql.Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                for (RecordOperation op : operations) {
                    route(op.model()).applyOperation(c, op);
                }
                c.commit();
            } catch (Exception e) {
                c.rollback();
                if (e instanceof RuntimeException re) {
                    throw re;
                }
                if (e instanceof SQLException se) {
                    throw se;
                }
                throw new IllegalStateException(e);
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new IllegalArgumentException("Duplicate id in batch: " + e.getMessage());
        } catch (SQLException e) {
            throw new IllegalStateException("batch failed: cross-model transaction", e);
        }
    }
}
