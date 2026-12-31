package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 P 验收：类型化 JDBC 列存储（真实类型绑定，消除 JSON CLOB 方案的类型精度劣势）。 */
class TypedJdbcRecordStoreTest {

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("paid", FieldType.BOOLEAN))));
    }

    private static JDBCDataSource dataSource(String url) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl(url);
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    private static String fileUrl(Path dir, String name) {
        String base = dir.resolve(name).toAbsolutePath().toString().replace('\\', '/');
        return "jdbc:hsqldb:file:" + base + ";shutdown=true";
    }

    @Test
    void typedColumnsPersistAndRestoreWithPrecision(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        String url = fileUrl(dir, "typed_db");
        TypedJdbcRecordStore store = new TypedJdbcRecordStore(dataSource(url), orderPlan());

        store.insert("t_order", "1", Map.of(
                "id", 1L, "tenant_id", "t1", "owner_user_id", "alice",
                "amount", new BigDecimal("12345.67"), "paid", true));

        // 新实例验证类型化持久化
        TypedJdbcRecordStore reloaded = new TypedJdbcRecordStore(dataSource(url), orderPlan());
        Map<String, Object> r1 = reloaded.findById("t_order", "1").orElseThrow();
        assertEquals(1L, r1.get("id"));
        assertEquals("t1", r1.get("tenant_id"));
        assertEquals("alice", r1.get("owner_user_id"));
        assertEquals(new BigDecimal("12345.67"), r1.get("amount"), "DECIMAL 类型化列精确恢复");
        assertEquals(true, r1.get("paid"), "BOOLEAN 类型化列恢复");
    }

    @Test
    void typedColumnsRejectDuplicateAndSupportCrudLifecycle(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        String url = fileUrl(dir, "typed_crud");
        TypedJdbcRecordStore store = new TypedJdbcRecordStore(dataSource(url), orderPlan());
        store.insert("t_order", "1", Map.of(
                "id", 1L, "tenant_id", "t1", "owner_user_id", "alice", "amount", new BigDecimal("10")));
        assertThrows(IllegalArgumentException.class,
                () -> store.insert("t_order", "1", Map.of(
                        "id", 1L, "tenant_id", "t1", "owner_user_id", "alice", "amount", new BigDecimal("20"))));

        store.update("t_order", "1", Map.of(
                "id", 1L, "tenant_id", "t1", "owner_user_id", "alice", "amount", new BigDecimal("99")));
        assertEquals(0, new BigDecimal("99").compareTo(
                (BigDecimal) store.findById("t_order", "1").orElseThrow().get("amount")));

        store.delete("t_order", "1");
        assertTrue(store.findById("t_order", "1").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> store.update("t_order", "999", Map.of(
                        "id", 999L, "tenant_id", "t1", "owner_user_id", "alice",
                        "amount", new BigDecimal("1"))));
    }
}
