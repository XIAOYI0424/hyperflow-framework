package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AS 验收：类型化列存储与多模型目录的批量原子写（跨模型单连接事务 + 回滚）。 */
class TypedJdbcCatalogBatchTest {

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required())));
    }

    private static ExecutionPlan productPlan() {
        return new ModelCompiler().compile(new ModelDef("Product", 1, true, null, 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("name", FieldType.STRING).required())));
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
    void crossModelBatchCommitsAtomicallyAndRollsBackOnFailure(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        String url = fileUrl(dir, "catalog_batch");
        TypedJdbcCatalogStore catalog = new TypedJdbcCatalogStore(dataSource(url))
                .register(orderPlan()).register(productPlan());
        assertEquals(2, catalog.modelCount());

        catalog.batch(List.of(
                RecordOperation.insert("t_order", "1", Map.of("id", 1L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 10.0)),
                RecordOperation.insert("Product", "1", Map.of("id", 1L, "tenant_id", "t1",
                        "name", "键盘"))));
        assertEquals(10L, ((Number) catalog.findById("t_order", "1").orElseThrow().get("amount")).longValue());
        assertEquals("键盘", catalog.findById("Product", "1").orElseThrow().get("name"));
        assertEquals(1L, catalog.versionOf("t_order", "1"));
        assertEquals(1L, catalog.versionOf("Product", "1"));

        // 跨模型回滚：第 2 条重复插入失败 → 第 1 条的更新与删除一并撤销，版本表不变
        assertThrows(IllegalArgumentException.class, () -> catalog.batch(List.of(
                RecordOperation.update("t_order", "1", Map.of("id", 1L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 99.0)),
                RecordOperation.delete("Product", "1"),
                RecordOperation.insert("t_order", "1", Map.of("id", 1L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 1.0)))));
        assertEquals(10L, ((Number) catalog.findById("t_order", "1").orElseThrow().get("amount")).longValue());
        assertTrue(catalog.findById("Product", "1").isPresent(), "另一模型的删除被回滚");
        assertEquals(1L, catalog.versionOf("t_order", "1"), "版本计数随事务回滚");
        assertEquals(1L, catalog.versionOf("Product", "1"));

        // 未知模型 fail-closed，不动任何数据
        assertThrows(IllegalArgumentException.class, () -> catalog.batch(List.of(
                RecordOperation.insert("t_ghost", "1", Map.of("id", 1L)))));
    }

    @Test
    void singleModelTypedStoreBatchUsesTransaction(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        TypedJdbcRecordStore store = new TypedJdbcRecordStore(dataSource(fileUrl(dir, "single_batch")), orderPlan());
        store.batch(List.of(
                RecordOperation.insert("t_order", "1", Map.of("id", 1L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 5.0)),
                RecordOperation.insert("t_order", "2", Map.of("id", 2L, "tenant_id", "t1",
                        "owner_user_id", "bob", "amount", 6.0))));
        assertEquals(2, store.findAll("t_order").size());

        assertThrows(IllegalArgumentException.class, () -> store.batch(List.of(
                RecordOperation.insert("t_order", "3", Map.of("id", 3L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 7.0)),
                RecordOperation.update("t_order", "999", Map.of("id", 9L, "tenant_id", "t1",
                        "owner_user_id", "alice", "amount", 8.0)))));
        assertTrue(store.findById("t_order", "3").isEmpty(), "失败批次的插入被回滚");
    }
}
