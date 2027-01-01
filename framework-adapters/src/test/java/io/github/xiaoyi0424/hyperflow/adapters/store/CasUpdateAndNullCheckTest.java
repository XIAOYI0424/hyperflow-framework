package io.github.xiaoyi0424.hyperflow.adapters.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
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
    void nullValueFailsWithFieldNameInsteadOfBareNpe(@TempDir Path dir) {
        assertThrowsWithFieldName(new FileRecordStore(dir));
        assertThrowsWithFieldName(new InMemoryRecordStore());
    }

    private static void assertThrowsWithFieldName(io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store) {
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
