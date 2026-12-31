package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JdbcRecordStoreTest {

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
    void persistsAcrossDataSourcesAndRoundTripsTypes(@TempDir Path dir) {
        String url = fileUrl(dir, "hfdb_persist");
        JdbcRecordStore store = new JdbcRecordStore(dataSource(url));
        store.insert("t_order", "1", Map.of(
                "id", 1L, "tenant_id", "t1", "amount", 99.5, "paid", true,
                "note", "含\t制表符;逗号,与\"引号"));
        store.insert("t_order", "2", Map.of("id", 2L, "tenant_id", "t1", "amount", 10.0));

        // 新数据源 + 新适配器实例：验证数据真实落库而非内存缓存
        JdbcRecordStore reopened = new JdbcRecordStore(dataSource(url));
        List<Map<String, Object>> all = reopened.findAll("t_order");
        assertEquals(2, all.size());
        Map<String, Object> r1 = reopened.findById("t_order", "1").orElseThrow();
        assertEquals(1L, r1.get("id"));
        assertEquals("t1", r1.get("tenant_id"));
        assertEquals(99.5, r1.get("amount"));
        assertEquals(true, r1.get("paid"));
        assertEquals("含\t制表符;逗号,与\"引号", r1.get("note"));

        reopened.update("t_order", "1", Map.of("id", 1L, "amount", 42.0));
        assertEquals(42.0, reopened.findById("t_order", "1").orElseThrow().get("amount"));
        reopened.delete("t_order", "2");
        assertTrue(reopened.findById("t_order", "2").isEmpty());
    }

    @Test
    void rejectsDuplicateAndIntegratesWithCrudEngine(@TempDir Path dir) {
        JdbcRecordStore store = new JdbcRecordStore(dataSource(fileUrl(dir, "hfdb_crud")));
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required())));
        CrudEngine engine = new CrudEngine(store, new AttributePermissionProvider());
        BizContext ctx = new BizContext("t1", "alice", "trace", "req",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));

        engine.create(plan, Map.of("id", 10L, "owner_user_id", "alice", "amount", 25.0), ctx);
        assertThrows(IllegalArgumentException.class, () ->
                engine.create(plan, Map.of("id", 10L, "owner_user_id", "alice", "amount", 25.0), ctx));
        assertEquals(1, engine.list(plan, ctx).size());
        assertEquals(25.0,
                ((Number) engine.findById(plan, 10L, ctx).orElseThrow().get("amount")).doubleValue());

        engine.delete(plan, 10L, ctx);
        assertTrue(engine.list(plan, ctx).isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> store.update("t_order", "missing", Map.of("id", 1L)));
    }
}
