package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AJ 验收：存储层查询下推——文件存储惰性二级索引（写时维护、重启可重建）、
 * 内存存储内存过滤、JDBC 存储等值索引表 + EXISTS 子查询下推；排序语义统一由
 * RecordQuery 提供。
 */
class StoreQueryPushdownTest {

    @Test
    void fileStoreFindUsesIndexAndTracksWrites(@TempDir Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_q", "1", Map.of("id", 1L, "tenant_id", "t1", "status", "ACTIVE", "score", 10L));
        store.insert("t_q", "2", Map.of("id", 2L, "tenant_id", "t1", "status", "ACTIVE", "score", 30L));
        store.insert("t_q", "3", Map.of("id", 3L, "tenant_id", "t2", "status", "DISABLED", "score", 20L));

        List<Map<String, Object>> active = store.find("t_q",
                RecordQuery.none().withFilter("status", "ACTIVE").withOrder(RecordQuery.Order.desc("score")));
        assertEquals(2, active.size());
        assertEquals(2L, ((Number) active.get(0).get("id")).longValue(), "score 降序");

        // 更新后索引同步：状态变更立刻反映到下推结果
        store.update("t_q", "2", Map.of("id", 2L, "tenant_id", "t1", "status", "DISABLED", "score", 30L));
        assertEquals(1, store.find("t_q", RecordQuery.none().withFilter("status", "ACTIVE")).size());
        // 数值与数值字符串收敛到同一索引键
        assertEquals(1, store.find("t_q", RecordQuery.none().withFilter("score", "10")).size());
        assertEquals(1, store.find("t_q", RecordQuery.none().withFilter("score", 10)).size());

        // 删除后索引同步（删除停用记录 id3，保留 ACTIVE 的 id1）
        store.delete("t_q", "3");
        assertTrue(store.find("t_q", RecordQuery.none().withFilter("score", "20")).isEmpty());

        // 新实例（模拟重启）：索引从数据文件惰性重建，结果一致
        FileRecordStore reloaded = new FileRecordStore(dir);
        assertEquals(1, reloaded.find("t_q", RecordQuery.none().withFilter("status", "ACTIVE")).size());
        assertEquals(2, reloaded.find("t_q", RecordQuery.none().withFilter("tenant_id", "t1")).size());
    }

    @Test
    void inMemoryStoreFindMatchesEngineSemantics() {
        InMemoryRecordStore store = new InMemoryRecordStore();
        store.insert("t_q", "1", Map.of("id", 1L, "status", "ACTIVE", "score", 10L));
        store.insert("t_q", "2", Map.of("id", 2L, "status", "DISABLED", "score", 20L));

        List<Map<String, Object>> found = store.find("t_q",
                RecordQuery.none().withFilter("status", "ACTIVE").withOrder(RecordQuery.Order.asc("score")));
        assertEquals(1, found.size());
        assertEquals(1L, ((Number) found.get(0).get("id")).longValue());
    }

    @Test
    void jdbcStorePushesEqualityFiltersDownThroughIndexTable(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl("jdbc:hsqldb:file:" + dir.resolve("hfdb_find").toAbsolutePath().toString()
                .replace('\\', '/') + ";shutdown=true");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcRecordStore store = new JdbcRecordStore(ds);
        store.insert("t_q", "1", Map.of("id", 1L, "tenant_id", "t1", "status", "ACTIVE", "score", 10L));
        store.insert("t_q", "2", Map.of("id", 2L, "tenant_id", "t1", "status", "ACTIVE", "score", 30L));
        store.insert("t_q", "3", Map.of("id", 3L, "tenant_id", "t2", "status", "DISABLED", "score", 20L));

        List<Map<String, Object>> active = store.find("t_q",
                RecordQuery.none().withFilter("status", "ACTIVE").withFilter("tenant_id", "t1")
                        .withOrder(RecordQuery.Order.desc("score")));
        assertEquals(2, active.size(), "双条件 EXISTS 下推");
        assertEquals(2L, ((Number) active.get(0).get("id")).longValue(), "score 降序");

        store.update("t_q", "1", Map.of("id", 1L, "tenant_id", "t1", "status", "DISABLED", "score", 10L));
        assertEquals(1, store.find("t_q", RecordQuery.none().withFilter("status", "ACTIVE")).size(),
                "更新后索引行同步重建");
        store.delete("t_q", "2");
        assertTrue(store.find("t_q", RecordQuery.none().withFilter("score", "30")).isEmpty(),
                "删除后索引行同步清理");
    }
}
