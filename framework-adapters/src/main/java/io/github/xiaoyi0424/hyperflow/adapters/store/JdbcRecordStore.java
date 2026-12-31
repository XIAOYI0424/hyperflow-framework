package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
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
import java.util.Optional;

/**
 * 补齐阶段 F · 真实 JDBC 持久化适配器：仅依赖 JDK {@code java.sql} 与宿主注入的
 * {@link DataSource}（零第三方 compile 依赖），记录以 JSON 负载存入通用表
 * {@code hf_records(model, id, payload)}，支持任意真实数据库驱动接入与事务持久化。
 */
public final class JdbcRecordStore implements RecordStorePort {
    public static final String TABLE = "hf_records";

    private final DataSource dataSource;

    public JdbcRecordStore(DataSource dataSource) {
        this.dataSource = dataSource;
        ensureSchema();
    }

    private void ensureSchema() {
        String ddl = "CREATE TABLE IF NOT EXISTS " + TABLE
                + " (model VARCHAR(128) NOT NULL, id VARCHAR(256) NOT NULL, payload CLOB NOT NULL,"
                + " PRIMARY KEY (model, id))";
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(ddl);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize JDBC record store schema", e);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        String sql = "INSERT INTO " + TABLE + " (model, id, payload) VALUES (?, ?, ?)";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.setString(3, JsonCodec.write(record));
            ps.executeUpdate();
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
    public void update(String model, String id, Map<String, Object> record) {
        String sql = "UPDATE " + TABLE + " SET payload = ? WHERE model = ? AND id = ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, JsonCodec.write(record));
            ps.setString(2, model);
            ps.setString(3, id);
            if (ps.executeUpdate() == 0) {
                throw new IllegalArgumentException("Not found: " + id);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("update failed: " + model + "/" + id, e);
        }
    }

    @Override
    public void delete(String model, String id) {
        String sql = "DELETE FROM " + TABLE + " WHERE model = ? AND id = ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, model);
            ps.setString(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("delete failed: " + model + "/" + id, e);
        }
    }
}
