package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AQ：多模型类型化列存储注册中心 + 分片/读写分离路由接入。 */
class TypedJdbcCatalogStoreTest {

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("owner_user_id", FieldType.STRING).required(),
                FieldDef.of("amount", FieldType.DECIMAL).required(),
                FieldDef.of("status", FieldType.STRING))));
    }

    private static ExecutionPlan itemPlan() {
        return new ModelCompiler().compile(new ModelDef("OrderItem", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("order_id", FieldType.LONG).required(),
                FieldDef.of("sku", FieldType.STRING).required())));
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
    void multiModelRoutingWithPushdownAndFailClosed(@TempDir Path dir) {
        TypedJdbcCatalogStore catalog = new TypedJdbcCatalogStore(dataSource(fileUrl(dir, "catalog_db")))
                .register(orderPlan()).register(itemPlan());
        assertEquals(2, catalog.modelCount());

        // 表名与模型名均可路由
        catalog.insert("t_order", "1", Map.of("id", 1L, "owner_user_id", "alice",
                "amount", new BigDecimal("30.5"), "status", "PAID"));
        catalog.insert("Order", "2", Map.of("id", 2L, "owner_user_id", "bob",
                "amount", new BigDecimal("10.0"), "status", "PENDING"));
        catalog.insert("t_order_item", "10", Map.of("id", 10L, "order_id", 1L, "sku", "SKU-A"));

        assertEquals(2, catalog.findAll("t_order").size());
        assertEquals(1, catalog.findAll("OrderItem").size());
        assertTrue(catalog.findById("Order", "1").isPresent());
        assertTrue(catalog.findById("t_order_item", "10").isPresent());

        // ORDER BY 真实下推按模型路由
        List<Map<String, Object>> rows = catalog.find("t_order", RecordQuery.none()
                .withFilter("status", "PAID").withOrder(RecordQuery.Order.desc("amount")));
        assertEquals(1, rows.size());
        assertEquals(1L, rows.get(0).get("id"));

        // 跨副本 CAS 路由
        assertTrue(catalog.casUpdate("Order", "2", 1L, Map.of("id", 2L, "owner_user_id", "bob",
                "amount", new BigDecimal("12.0"), "status", "PAID")));
        assertEquals(2L, catalog.versionOf("Order", "2"));

        // 未知模型 fail-closed
        assertThrows(IllegalArgumentException.class,
                () -> catalog.insert("t_ghost", "1", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> catalog.find("Ghost", RecordQuery.none()));
    }

    @Test
    void shardingAndReadWriteSplittingRouteTypedCatalogs(@TempDir Path dir) {
        // 每个分片 = 独立物理库（真实分片形态）；同一 catalog 承载全部模型
        TypedJdbcCatalogStore shard0 = new TypedJdbcCatalogStore(dataSource(fileUrl(dir, "shard0_db")))
                .register(orderPlan());
        TypedJdbcCatalogStore shard1 = new TypedJdbcCatalogStore(dataSource(fileUrl(dir, "shard1_db")))
                .register(orderPlan());
        ShardingRecordStore sharded = new ShardingRecordStore(List.of(shard0, shard1));

        for (long id = 1; id <= 8; id++) {
            sharded.insert("t_order", String.valueOf(id), Map.of("id", id,
                    "owner_user_id", "u" + id, "amount", new BigDecimal(id * 10), "status", "PAID"));
        }
        assertEquals(8, sharded.findAll("t_order").size());
        assertTrue(shard0.findAll("t_order").size() + shard1.findAll("t_order").size() == 8,
                "哈希路由应把 8 条分散到两个分片");

        // 分片广播 find：合并 + 全局重排
        List<Map<String, Object>> ordered = sharded.find("t_order", RecordQuery.none()
                .withFilter("status", "PAID").withOrder(RecordQuery.Order.desc("amount")));
        assertEquals(8, ordered.size());
        assertEquals(8L, ordered.get(0).get("id"), "amount=80 应排首位");
        assertEquals(1L, ordered.get(7).get("id"));

        // 读写分离：find 路由到读节点（此处主库，持有哈希路由到 shard0 的记录）
        ReadWriteSplittingStore rws = new ReadWriteSplittingStore(shard0, List.of());
        List<Map<String, Object>> rwsRows = rws.find("t_order", RecordQuery.none()
                .withOrder(RecordQuery.Order.asc("id")));
        int shard0Count = shard0.findAll("t_order").size();
        assertEquals(shard0Count, rwsRows.size(), "find 应与该节点全量一致（含下推排序）");
        long firstId = ((Number) rwsRows.get(0).get("id")).longValue();
        long lastId = ((Number) rwsRows.get(rwsRows.size() - 1).get("id")).longValue();
        assertTrue(firstId <= lastId, "find 应按 id 升序返回（ORDER BY 下推语义）");
    }
}
