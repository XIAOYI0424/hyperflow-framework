package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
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
import java.util.Optional;

/**
 * 补齐阶段 P · 类型化 JDBC 存储适配器：按 {@link ExecutionPlan} 建真实类型化列
 * （BIGINT/VARCHAR/DECIMAL/BOOLEAN/TIMESTAMP），参数绑定使用对应 setLong/setString/
 * setBigDecimal/setBoolean/setTimestamp，消除 JSON CLOB 方案的类型精度与查询劣势。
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
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Failed to create table " + plan.tableName() + " (DDL: " + plan.ddl() + ")", e);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        List<String> cols = new ArrayList<>(plan.fields().keySet());
        String placeholders = String.join(",", java.util.Collections.nCopies(cols.size(), "?"));
        String sql = "INSERT INTO " + plan.tableName() + " (" + String.join(",", cols)
                + ") VALUES (" + placeholders + ")";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            bindParams(ps, plan, record, cols);
            ps.executeUpdate();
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

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        List<String> cols = new ArrayList<>(plan.fields().keySet());
        cols.remove(plan.primaryKey());
        if (cols.isEmpty()) {
            return;
        }
        String sets = String.join(",", cols.stream().map(c -> c + " = ?").toList());
        String sql = "UPDATE " + plan.tableName() + " SET " + sets
                + " WHERE " + plan.primaryKey() + " = ?";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            int idx = 1;
            for (String col : cols) {
                bindParam(ps, idx++, plan.fields().get(col), record.get(col));
            }
            bindPrimaryKey(ps, idx, plan.primaryKey(), id);
            if (ps.executeUpdate() == 0) {
                throw new IllegalArgumentException("Not found: " + id);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("update failed: " + model + "/" + id, e);
        }
    }

    @Override
    public void delete(String model, String id) {
        String sql = "DELETE FROM " + plan.tableName() + " WHERE " + plan.primaryKey() + " = ?";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            bindPrimaryKey(ps, plan.primaryKey(), id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("delete failed: " + model + "/" + id, e);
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
