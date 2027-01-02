package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordChecks;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 补齐阶段 F · 真实 JDBC 持久化适配器：仅依赖 JDK {@code java.sql} 与宿主注入的
 * {@link DataSource}（零第三方 compile 依赖），记录以 JSON 负载存入通用表
 * {@code hf_records(model, id, payload)}，支持任意真实数据库驱动接入与事务持久化。
 *
 * <p>补齐阶段 AJ~AK：新增 {@code hf_index(model, field, value, id)} 索引表——
 * 写入时按字段维护等值索引，{@link #find} 将等值过滤下推为 EXISTS 子查询
 * （真实 SQL 谓词；排序因 JSON 负载列不可移植而在适配器层按 {@link RecordQuery} 语义执行）；
 * {@link #batch} 用单连接事务（setAutoCommit=false + commit/rollback）保证原子性。
 * 权限与投影仍由 CrudEngine 统一执行，下推不改变治理语义。
 */
public final class JdbcRecordStore implements RecordStorePort {
    public static final String TABLE = "hf_records";
    public static final String INDEX_TABLE = "hf_index";
    public static final String VERSION_TABLE = "hf_record_version";

    private final DataSource dataSource;

    public JdbcRecordStore(DataSource dataSource) {
        this.dataSource = dataSource;
        ensureSchema();
    }

    private void ensureSchema() {
        String ddl = "CREATE TABLE IF NOT EXISTS " + TABLE
                + " (model VARCHAR(128) NOT NULL, id VARCHAR(256) NOT NULL, payload CLOB NOT NULL,"
                + " PRIMARY KEY (model, id))";
        String indexDdl = "CREATE TABLE IF NOT EXISTS " + INDEX_TABLE
                + " (model VARCHAR(128) NOT NULL, field VARCHAR(128) NOT NULL,"
                + " value VARCHAR(512) NOT NULL, id VARCHAR(256) NOT NULL)";
        String indexIdx = "CREATE INDEX IF NOT EXISTS " + INDEX_TABLE + "_lookup ON " + INDEX_TABLE
                + " (model, field, value)";
        String versionDdl = "CREATE TABLE IF NOT EXISTS " + VERSION_TABLE
                + " (model VARCHAR(128) NOT NULL, id VARCHAR(256) NOT NULL, version BIGINT NOT NULL,"
                + " PRIMARY KEY (model, id))";
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(ddl);
            statement.execute(indexDdl);
            statement.execute(indexIdx);
            statement.execute(versionDdl);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize JDBC record store schema", e);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                insertRow(connection, model, id, record);
                replaceIndex(connection, model, id, record);
                bumpVersion(connection, model, id);
                connection.commit();
            } catch (Exception e) {
                throw rollbackAndRethrow(connection, e);
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
        } catch (SQLException e) {
            throw new IllegalStateException("insert failed: " + model + "/" + id, e);
        }
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        String sql = "SELECT payload FROM " + TABLE + " WHERE model = ? AND id = ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(JsonCodec.parseObject(rs.getString(1)));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("findById failed: " + model + "/" + id, e);
        }
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        String sql = "SELECT payload FROM " + TABLE + " WHERE model = ? ORDER BY id";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(JsonCodec.parseObject(rs.getString(1)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("findAll failed: " + model, e);
        }
        return List.copyOf(out);
    }

    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        Objects.requireNonNull(query, "query");
        Set<String> fields = new TreeSet<>(query.filters().keySet());
        StringBuilder sql = new StringBuilder("SELECT payload FROM ").append(TABLE).append(" WHERE model = ?");
        for (String field : fields) {
            sql.append(" AND EXISTS (SELECT 1 FROM ").append(INDEX_TABLE)
                    .append(" ix WHERE ix.model = ").append(TABLE).append(".model")
                    .append(" AND ix.id = ").append(TABLE).append(".id")
                    .append(" AND ix.field = ? AND ix.value = ?)");
        }
        sql.append(" ORDER BY id");
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            int i = 1;
            ps.setString(i++, model);
            for (String field : fields) {
                ps.setString(i++, field);
                ps.setString(i++, RecordKeyNormalizer.normalizeKey(query.filters().get(field)));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(JsonCodec.parseObject(rs.getString(1)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("find failed: " + model, e);
        }
        // 排序在适配器层按 RecordQuery 语义执行（JSON 负载列不可移植排序）
        if (!query.orders().isEmpty()) {
            List<Map<String, Object>> sorted = new ArrayList<>(out);
            sorted.sort(query.sortComparator());
            return List.copyOf(sorted);
        }
        return List.copyOf(out);
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String sql = "UPDATE " + TABLE + " SET payload = ? WHERE model = ? AND id = ?";
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, JsonCodec.write(record));
                    ps.setString(2, model);
                    ps.setString(3, id);
                    if (ps.executeUpdate() == 0) {
                        throw new IllegalArgumentException("Not found: " + id);
                    }
                }
                replaceIndex(connection, model, id, record);
                bumpVersion(connection, model, id);
                connection.commit();
            } catch (Exception e) {
                throw rollbackAndRethrow(connection, e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("update failed: " + model + "/" + id, e);
        }
    }

    @Override
    public void delete(String model, String id) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                deleteRow(connection, model, id);
                connection.commit();
            } catch (Exception e) {
                throw rollbackAndRethrow(connection, e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("delete failed: " + model + "/" + id, e);
        }
    }

    /**
     * 回滚后按原类型重抛：SQL 异常直接抛出，由外层 catch 精确映射为业务语义异常
     * （SQLIntegrityConstraintViolationException → IllegalArgumentException 等）。
     */
    private static RuntimeException rollbackAndRethrow(Connection connection, Exception e) throws SQLException {
        connection.rollback();
        if (e instanceof RuntimeException re) {
            throw re;
        }
        if (e instanceof SQLException se) {
            throw se;
        }
        throw new IllegalStateException(e);
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                for (RecordOperation op : operations) {
                    RecordChecks.requireNoNullValues(op.model(), op.id(), op.record());
                    switch (op.type()) {
                        case INSERT -> {
                            insertRow(connection, op.model(), op.id(), op.record());
                            replaceIndex(connection, op.model(), op.id(), op.record());
                            bumpVersion(connection, op.model(), op.id());
                        }
                        case UPDATE -> {
                            String sql = "UPDATE " + TABLE + " SET payload = ? WHERE model = ? AND id = ?";
                            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                                ps.setString(1, JsonCodec.write(op.record()));
                                ps.setString(2, op.model());
                                ps.setString(3, op.id());
                                if (ps.executeUpdate() == 0) {
                                    throw new IllegalArgumentException("Not found: " + op.id());
                                }
                            }
                            replaceIndex(connection, op.model(), op.id(), op.record());
                            bumpVersion(connection, op.model(), op.id());
                        }
                        case DELETE -> deleteRow(connection, op.model(), op.id());
                        default -> throw new IllegalStateException("Unknown operation type: " + op.type());
                    }
                }
                connection.commit();
            } catch (Exception e) {
                throw rollbackAndRethrow(connection, e);
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new IllegalArgumentException("Duplicate id in batch: " + e.getMessage());
        } catch (SQLException e) {
            throw new IllegalStateException("batch failed", e);
        }
    }

    private void insertRow(Connection connection, String model, String id, Map<String, Object> record)
            throws SQLException {
        String sql = "INSERT INTO " + TABLE + " (model, id, payload) VALUES (?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.setString(3, JsonCodec.write(record));
            ps.executeUpdate();
        }
    }

    private void deleteRow(Connection connection, String model, String id) throws SQLException {
        String sql = "DELETE FROM " + TABLE + " WHERE model = ? AND id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        }
        String clearIndex = "DELETE FROM " + INDEX_TABLE + " WHERE model = ? AND id = ?";
        try (PreparedStatement ps = connection.prepareStatement(clearIndex)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        }
        String clearVersion = "DELETE FROM " + VERSION_TABLE + " WHERE model = ? AND id = ?";
        try (PreparedStatement ps = connection.prepareStatement(clearVersion)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        }
    }

    /** 重建 (model, id) 的全部字段索引行。 */
    private void replaceIndex(Connection connection, String model, String id, Map<String, Object> record)
            throws SQLException {
        String clear = "DELETE FROM " + INDEX_TABLE + " WHERE model = ? AND id = ?";
        try (PreparedStatement ps = connection.prepareStatement(clear)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        }
        String insert = "INSERT INTO " + INDEX_TABLE + " (model, field, value, id) VALUES (?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(insert)) {
            for (Map.Entry<String, Object> e : record.entrySet()) {
                ps.setString(1, model);
                ps.setString(2, e.getKey());
                ps.setString(3, RecordKeyNormalizer.normalizeKey(e.getValue()));
                ps.setString(4, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    @Override
    public long versionOf(String model, String id) {
        String sql = "SELECT version FROM " + VERSION_TABLE + " WHERE model = ? AND id = ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("versionOf failed: " + model + "/" + id, e);
        }
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                // 原子认领版本号：并发 CAS 仅有一个事务能命中 expectedVersion
                int claimed;
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE " + VERSION_TABLE + " SET version = version + 1"
                                + " WHERE model = ? AND id = ? AND version = ?")) {
                    ps.setString(1, model);
                    ps.setString(2, id);
                    ps.setLong(3, expectedVersion);
                    claimed = ps.executeUpdate();
                }
                if (claimed == 0) {
                    connection.rollback();
                    return false;
                }
                String sql = "UPDATE " + TABLE + " SET payload = ? WHERE model = ? AND id = ?";
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, JsonCodec.write(record));
                    ps.setString(2, model);
                    ps.setString(3, id);
                    if (ps.executeUpdate() == 0) {
                        connection.rollback();
                        return false;
                    }
                }
                replaceIndex(connection, model, id, record);
                connection.commit();
                return true;
            } catch (Exception e) {
                throw rollbackAndRethrow(connection, e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("casUpdate failed: " + model + "/" + id, e);
        }
    }

    /** 版本自增；存量数据无版本行时视为 0 → 1（与文件/内存存储语义一致）。 */
    private static void bumpVersion(Connection connection, String model, String id) throws SQLException {
        String update = "UPDATE " + VERSION_TABLE + " SET version = version + 1 WHERE model = ? AND id = ?";
        try (PreparedStatement ps = connection.prepareStatement(update)) {
            ps.setString(1, model);
            ps.setString(2, id);
            if (ps.executeUpdate() > 0) {
                return;
            }
        }
        String insert = "INSERT INTO " + VERSION_TABLE + " (model, id, version) VALUES (?, ?, 1)";
        try (PreparedStatement ps = connection.prepareStatement(insert)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        }
    }
}
