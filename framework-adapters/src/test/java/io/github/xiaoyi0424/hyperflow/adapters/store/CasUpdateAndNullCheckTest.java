package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AG/AH 验收：存储层 CAS 乐观锁（版本计数持久化）与 null 值字段级明确报错。
 */
class CasUpdateAndNullCheckTest {

    @Test
    void casUpdateSucceedsOnlyOnMatchingVersion(@TempDir Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertEquals(1L, store.versionOf("t_order", "1"), "insert 后版本为 1");

        assertTrue(store.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 20.0)));
        assertEquals(2L, store.versionOf("t_order", "1"));
        assertEquals(20.0, store.findById("t_order", "1").orElseThrow().get("amount"));

        assertFalse(store.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 30.0)),
                "版本不匹配时 CAS 失败且原记录不变");
        assertEquals(20.0, store.findById("t_order", "1").orElseThrow().get("amount"));

        assertFalse(store.casUpdate("t_order", "missing", 1L, Map.of("id", 2L)));
    }

    @Test
    void versionsSurviveRestartAndPlainUpdateBumpsVersion(@TempDir Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        store.insert("t_order", "2", Map.of("id", 2L, "amount", 10.0));
        store.update("t_order", "1", Map.of("id", 1L, "amount", 11.0));
        assertEquals(2L, store.versionOf("t_order", "1"));

        // 新实例模拟进程重启：版本号从数据文件恢复
        FileRecordStore reloaded = new FileRecordStore(dir);
        assertEquals(2L, reloaded.versionOf("t_order", "1"));
        assertEquals(1L, reloaded.versionOf("t_order", "2"));
        assertTrue(reloaded.casUpdate("t_order", "1", 2L, Map.of("id", 1L, "amount", 12.0)),
                "重启后 CAS 基于恢复的版本号继续生效");
        assertEquals(12.0, reloaded.findById("t_order", "1").orElseThrow().get("amount"));
    }

    @Test
    void inMemoryStoreMatchesFileStoreCasContract() {
        InMemoryRecordStore store = new InMemoryRecordStore();
        store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertTrue(store.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 20.0)));
        assertFalse(store.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 30.0)));
        assertEquals(2L, store.versionOf("t_order", "1"));
        assertEquals(20.0, store.findById("t_order", "1").orElseThrow().get("amount"));
        store.delete("t_order", "1");
        assertFalse(store.casUpdate("t_order", "1", 2L, Map.of("id", 1L)));
    }

    @Test
    void jdbcStoreMatchesCasContract(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl("jdbc:hsqldb:file:" + dir.resolve("casdb").toAbsolutePath().toString().replace('\\', '/')
                + ";shutdown=true");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcRecordStore store = new JdbcRecordStore(ds);
        store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertEquals(1L, store.versionOf("t_order", "1"));
        store.update("t_order", "1", Map.of("id", 1L, "amount", 11.0));
        assertEquals(2L, store.versionOf("t_order", "1"));
        assertTrue(store.casUpdate("t_order", "1", 2L, Map.of("id", 1L, "amount", 20.0)));
        assertEquals(3L, store.versionOf("t_order", "1"));
        assertFalse(store.casUpdate("t_order", "1", 2L, Map.of("id", 1L, "amount", 30.0)));
        assertEquals(20.0, ((Number) store.findById("t_order", "1").orElseThrow().get("amount")).doubleValue());
        store.delete("t_order", "1");
        assertEquals(0L, store.versionOf("t_order", "1"));
    }

    @Test
    void nullValueFailsWithFieldNameInsteadOfBareNpe(@TempDir Path dir) {
        assertThrowsWithFieldName(new FileRecordStore(dir));
        assertThrowsWithFieldName(new InMemoryRecordStore());
    }

    @Test
    void findByIdReturnsMutableCopyConsistentAcrossStores(@TempDir Path dir) {
        List<RecordStorePort> stores = List.of(new InMemoryRecordStore(), new FileRecordStore(dir));
        for (RecordStorePort store : stores) {
            store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
            Map<String, Object> fetched = store.findById("t_order", "1").orElseThrow();
            assertDoesNotThrow(() -> fetched.put("amount", 999.0),
                    "findById 应返回可写副本，与 File/JDBC 契约保持一致");
            assertEquals(10.0, store.findById("t_order", "1").orElseThrow().get("amount"),
                    "修改返回副本不得污染存储内部数据");
        }
    }

    @Test
    void fileAndJdbcShareIndexKeyNormalization(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl("jdbc:hsqldb:file:" + dir.resolve("normdb").toAbsolutePath().toString().replace('\\', '/')
                + ";shutdown=true");
        ds.setUser("sa");
        ds.setPassword("");
        List<RecordStorePort> stores = List.of(new FileRecordStore(dir), new JdbcRecordStore(ds));
        for (RecordStorePort store : stores) {
            store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
            assertEquals(1, store.find("t_order", new RecordQuery(Map.of("amount", 10), List.of(), 0, 0)).size(),
                    "整数 10 与 10.0 应归一化到同一索引键");
            assertEquals(1, store.find("t_order", new RecordQuery(Map.of("amount", "10.0"), List.of(), 0, 0)).size(),
                    "数值字符串 \"10.0\" 应归一化到同一索引键");
            assertEquals(0, store.find("t_order", new RecordQuery(Map.of("amount", 99), List.of(), 0, 0)).size());
            store.insert("t_order", "2", Map.of("id", 2L, "amount", 9007199254740993L));
            assertEquals(1, store.find("t_order",
                    new RecordQuery(Map.of("amount", "9007199254740993"), List.of(), 0, 0)).size(),
                    "超过 2^53 的大整数不得因 double 转换丢精度");
        }
    }

    private static void assertThrowsWithFieldName(RecordStorePort store) {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("id", 1L);
        bad.put("submitted_at", null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.insert("t_attempt", "1", bad));
        assertTrue(e.getMessage().contains("submitted_at"), "报错必须指明字段名");
        assertTrue(e.getMessage().contains("t_attempt"));

        store.insert("t_attempt", "2", Map.of("id", 2L));
        Map<String, Object> badUpdate = new LinkedHashMap<>();
        badUpdate.put("id", 2L);
        badUpdate.put("detail", null);
        IllegalArgumentException updateError = assertThrows(IllegalArgumentException.class,
                () -> store.update("t_attempt", "2", badUpdate));
        assertTrue(updateError.getMessage().contains("detail"));
    }
}
