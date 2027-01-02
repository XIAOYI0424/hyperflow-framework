package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * 补齐阶段 P · 类型化 JDBC 存储适配器：按 {@link ExecutionPlan} 建真实类型化列
 * （BIGINT/VARCHAR/DECIMAL/BOOLEAN/TIMESTAMP），参数绑定使用对应 setLong/setString/
 * setBigDecimal/setBoolean/setTimestamp，消除 JSON CLOB 方案的类型精度与查询劣势。
 *
 * <p>补齐阶段 AO · 真实 ORDER BY 下推：{@link #find} 将等值过滤与排序下推为
 * 类型化列上的 {@code WHERE col = ?} 与 {@code ORDER BY col [ASC|DESC]} 真实 SQL——
 * 数值列按数值序、时间列按时间序，消除 JSON 负载列不可移植排序的劣势。
 * 与 AJ 契约一致：返回候选集已过滤已排序、未分页；分页由引擎在权限过滤后执行（治理不搬家）。
 */
public final class TypedJdbcRecordStore implements RecordStorePort {
    private final DataSource dataSource;
    private final ExecutionPlan plan;

    public TypedJdbcRecordStore(DataSource dataSource, ExecutionPlan plan) {
        this.dataSource = dataSource;
        this.plan = plan;
        ensureSchema();
    }

    private void ensureSchema() {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            for (String stmt : plan.ddl().split(";")) {
                String trimmed = stmt.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (trimmed.startsWith("CREATE TABLE") && !trimmed.contains("IF NOT EXISTS")) {
                    trimmed = trimmed.replaceFirst("(?i)CREATE TABLE", "CREATE TABLE IF NOT EXISTS");
                }
                if (trimmed.startsWith("CREATE INDEX") && !trimmed.contains("IF NOT EXISTS")) {
                    trimmed = trimmed.replaceFirst("(?i)CREATE INDEX", "CREATE INDEX IF NOT EXISTS");
                }
                st.execute(trimmed);
            }
            st.execute("CREATE TABLE IF NOT EXISTS " + VERSION_TABLE
                    + " (model VARCHAR(128) NOT NULL, id VARCHAR(128) NOT NULL, version BIGINT NOT NULL,"
                    + " PRIMARY KEY (model, id))");
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Failed to create table " + plan.tableName() + " (DDL: " + plan.ddl() + ")", e);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        try (Connection c = dataSource.getConnection()) {
            applyInsert(c, model, id, record);
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
        } catch (SQLException e) {
            throw new IllegalStateException("insert failed: " + model + "/" + id, e);
        }
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        String sql = "SELECT * FROM " + plan.tableName() + " WHERE " + plan.primaryKey() + " = ?";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            bindPrimaryKey(ps, plan.primaryKey(), id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(extractRecord(rs, plan));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("findById failed: " + model + "/" + id, e);
        }
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        String sql = "SELECT * FROM " + plan.tableName();
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(extractRecord(rs, plan));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("findAll failed: " + model, e);
        }
        return out;
    }

    /**
     * 真实下推（阶段 AO）：等值过滤 + ORDER BY 下推为类型化列上的真实 SQL。
     * 过滤值按列类型绑定（数值/数值字符串对 LONG/DECIMAL 列统一数值化），
     * 未声明字段直接拒绝（fail-closed，防注入面）；过滤 null 不受支持。
     */
    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        Objects.requireNonNull(query, "query");
        TreeSet<String> filterFields = new TreeSet<>(query.filters().keySet());
        for (String field : filterFields) {
            FieldDef def = plan.fields().get(field);
            if (def == null) {
                throw new IllegalArgumentException("Unknown filter field: " + field);
            }
            if (query.filters().get(field) == null) {
                throw new IllegalArgumentException("Null filter is not supported for pushdown: " + field);
            }
        }
        for (RecordQuery.Order order : query.orders()) {
            if (!plan.fields().containsKey(order.field())) {
                throw new IllegalArgumentException("Unknown order field: " + order.field());
            }
        }
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(plan.tableName());
        List<String> filterList = new ArrayList<>(filterFields);
        for (int i = 0; i < filterList.size(); i++) {
            sql.append(i == 0 ? " WHERE " : " AND ").append(filterList.get(i)).append(" = ?");
        }
        if (!query.orders().isEmpty()) {
            sql.append(" ORDER BY ");
            List<String> terms = new ArrayList<>();
            for (RecordQuery.Order order : query.orders()) {
                terms.add(order.field() + (order.descending() ? " DESC" : " ASC"));
            }
            sql.append(String.join(", ", terms));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int idx = 1;
            for (String field : filterList) {
                bindParam(ps, idx++, plan.fields().get(field), normalizedValue(
                        plan.fields().get(field), query.filters().get(field)));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(extractRecord(rs, plan));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("find failed: " + model, e);
        }
        return List.copyOf(out);
    }

    /** 过滤值按列类型归一化：数值/数值字符串对 LONG/DECIMAL 列数值化，其余转字符串。 */
    private static Object normalizedValue(FieldDef def, Object value) {
        try {
            return switch (def.type()) {
                case LONG -> value instanceof Number n ? n.longValue()
                        : Long.parseLong(String.valueOf(value));
                case DECIMAL -> value instanceof BigDecimal bd ? bd
                        : new BigDecimal(String.valueOf(value));
                case BOOLEAN -> value instanceof Boolean b ? b
                        : Boolean.parseBoolean(String.valueOf(value));
                default -> String.valueOf(value);
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Filter value '" + value + "' is not a valid " + def.type() + " for field "
                            + def.name());
        }
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        try (Connection c = dataSource.getConnection()) {
            applyUpdate(c, model, id, record);
        } catch (SQLException e) {
            throw new IllegalStateException("update failed: " + model + "/" + id, e);
        }
    }

    @Override
    public void delete(String model, String id) {
        try (Connection c = dataSource.getConnection()) {
            applyDelete(c, model, id);
        } catch (SQLException e) {
            throw new IllegalStateException("delete failed: " + model + "/" + id, e);
        }
    }

    /**
     * 批量原子写（补齐阶段 AS）：单连接事务执行本模型操作，
     * 全部成功或全部不生效；类型化列允许 NULL（按列可空性绑定），不做 null 预检。
     */
    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                for (RecordOperation op : operations) {
                    applyOperation(c, op);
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
            throw new IllegalStateException("batch failed: " + plan.modelName(), e);
        }
    }

    /**
     * 在指定连接上应用单个操作（不提交）：供本存储 batch 与
     * {@link TypedJdbcCatalogStore} 跨模型原子批写复用。
     */
    void applyOperation(Connection c, RecordOperation op) throws SQLException {
        switch (op.type()) {
            case INSERT -> applyInsert(c, op.model(), op.id(), op.record());
            case UPDATE -> applyUpdate(c, op.model(), op.id(), op.record());
            case DELETE -> applyDelete(c, op.model(), op.id());
            default -> throw new IllegalStateException("Unknown operation type: " + op.type());
        }
    }

    private void applyInsert(Connection c, String model, String id, Map<String, Object> record)
            throws SQLException {
        List<String> cols = new ArrayList<>(plan.fields().keySet());
        String placeholders = String.join(",", java.util.Collections.nCopies(cols.size(), "?"));
        String sql = "INSERT INTO " + plan.tableName() + " (" + String.join(",", cols)
                + ") VALUES (" + placeholders + ")";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bindParams(ps, plan, record, cols);
            ps.executeUpdate();
        }
        initVersion(c, model, id);
    }

    private void applyUpdate(Connection c, String model, String id, Map<String, Object> record)
            throws SQLException {
        List<String> cols = new ArrayList<>(plan.fields().keySet());
        cols.remove(plan.primaryKey());
        if (cols.isEmpty()) {
            return;
        }
        String sets = String.join(",", cols.stream().map(col -> col + " = ?").toList());
        String sql = "UPDATE " + plan.tableName() + " SET " + sets
                + " WHERE " + plan.primaryKey() + " = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int idx = 1;
            for (String col : cols) {
                bindParam(ps, idx++, plan.fields().get(col), record.get(col));
            }
            bindPrimaryKey(ps, idx, plan.primaryKey(), id);
            if (ps.executeUpdate() == 0) {
                throw new IllegalArgumentException("Not found: " + id);
            }
        }
        bumpVersion(c, model, id);
    }

    private void applyDelete(Connection c, String model, String id) throws SQLException {
        String sql = "DELETE FROM " + plan.tableName() + " WHERE " + plan.primaryKey() + " = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bindPrimaryKey(ps, plan.primaryKey(), id);
            ps.executeUpdate();
        }
        clearVersion(c, model, id);
    }

    /** 版本表常量：独立于记录表，跨副本共享（多副本 CAS 基础）。 */
    public static final String VERSION_TABLE = "hf_record_version";

    @Override
    public long versionOf(String model, String id) {
        String sql = "SELECT version FROM " + VERSION_TABLE + " WHERE model = ? AND id = ?";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, String.valueOf(id));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("versionOf failed: " + model + "/" + id, e);
        }
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        List<String> cols = new ArrayList<>(plan.fields().keySet());
        cols.remove(plan.primaryKey());
        String sets = String.join(",", cols.stream().map(c -> c + " = ?").toList());
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int claimed;
                try (PreparedStatement claim = c.prepareStatement(
                        "UPDATE " + VERSION_TABLE + " SET version = version + 1"
                                + " WHERE model = ? AND id = ? AND version = ?")) {
                    claim.setString(1, model);
                    claim.setString(2, String.valueOf(id));
                    claim.setLong(3, expectedVersion);
                    claimed = claim.executeUpdate();
                }
                if (claimed == 0) {
                    c.rollback();
                    return false;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + plan.tableName() + " SET " + sets
                                + " WHERE " + plan.primaryKey() + " = ?")) {
                    int idx = 1;
                    for (String col : cols) {
                        bindParam(ps, idx++, plan.fields().get(col), record.get(col));
                    }
                    bindPrimaryKey(ps, idx, plan.primaryKey(), id);
                    if (ps.executeUpdate() == 0) {
                        c.rollback();
                        return false;
                    }
                }
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("casUpdate failed: " + model + "/" + id, e);
        }
    }

    private void initVersion(Connection c, String model, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + VERSION_TABLE + " (model, id, version) VALUES (?, ?, 1)")) {
            ps.setString(1, model);
            ps.setString(2, String.valueOf(id));
            ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException ignored) {
            // 版本行已存在（重放/并发插入同 id 冲突时记录本身也会失败），保持原版本
        }
    }

    private void bumpVersion(Connection c, String model, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE " + VERSION_TABLE + " SET version = version + 1 WHERE model = ? AND id = ?")) {
            ps.setString(1, model);
            ps.setString(2, String.valueOf(id));
            if (ps.executeUpdate() == 0) {
                // 存量数据无版本行：首次更新视为 0 → 1（与 FileRecordStore 存量语义一致）
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO " + VERSION_TABLE + " (model, id, version) VALUES (?, ?, 1)")) {
                    ins.setString(1, model);
                    ins.setString(2, String.valueOf(id));
                    ins.executeUpdate();
                }
            }
        }
    }

    private void clearVersion(Connection c, String model, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM " + VERSION_TABLE + " WHERE model = ? AND id = ?")) {
            ps.setString(1, model);
            ps.setString(2, String.valueOf(id));
            ps.executeUpdate();
        }
    }

    private static void bindParams(PreparedStatement ps, ExecutionPlan plan,
                                   Map<String, Object> record, List<String> cols) throws SQLException {
        int idx = 1;
        for (String col : cols) {
            bindParam(ps, idx++, plan.fields().get(col), record.get(col));
        }
    }

    private static void bindParam(PreparedStatement ps, int idx,
                                  io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef field,
                                  Object value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, java.sql.Types.NULL);
            return;
        }
        switch (field.type()) {
            case LONG -> ps.setLong(idx, ((Number) value).longValue());
            case STRING -> ps.setString(idx, String.valueOf(value));
            case DECIMAL -> ps.setBigDecimal(idx, value instanceof BigDecimal bd ? bd
                    : new BigDecimal(String.valueOf(value)));
            case BOOLEAN -> ps.setBoolean(idx, (Boolean) value);
            case DATETIME -> ps.setTimestamp(idx,
                    value instanceof java.sql.Timestamp ts ? ts
                            : new java.sql.Timestamp(((Number) value).longValue()));
        }
    }

    private static void bindPrimaryKey(PreparedStatement ps, String pkCol, Object id) throws SQLException {
        bindPrimaryKey(ps, 1, pkCol, id);
    }

    private static void bindPrimaryKey(PreparedStatement ps, int idx, String pkCol, Object id) throws SQLException {
        if (id instanceof Number n) {
            ps.setLong(idx, n.longValue());
        } else {
            ps.setString(idx, String.valueOf(id));
        }
    }

    private static Map<String, Object> extractRecord(ResultSet rs, ExecutionPlan plan) throws SQLException {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String col : plan.fields().keySet()) {
            FieldType type = plan.fields().get(col).type();
            Object value = switch (type) {
                case LONG -> (Object) rs.getLong(col);
                case STRING -> rs.getString(col);
                case DECIMAL -> rs.getBigDecimal(col);
                case BOOLEAN -> rs.getBoolean(col);
                case DATETIME -> rs.getTimestamp(col) == null ? null
                        : rs.getTimestamp(col).getTime();
            };
            if (rs.wasNull()) {
                value = null;
            }
            out.put(col, value);
        }
        return out;
    }
}
