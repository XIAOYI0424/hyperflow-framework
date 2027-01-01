package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AK 验收：批量原子写——任一操作失败（重复/不存在/null）时
 * 全部回滚，不留半截数据；成功时整体生效且跨模型一致。
 */
class AtomicBatchWriteTest {

    @Test
    void fileStoreBatchAppliesAtomicallyAndRollsBackOnFailure(@TempDir Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_a", "seed", Map.of("id", 0L, "v", "old"));

        store.batch(List.of(
                RecordOperation.insert("t_a", "1", Map.of("id", 1L, "v", "a")),
                RecordOperation.update("t_a", "seed", Map.of("id", 0L, "v", "new")),
                RecordOperation.insert("t_b", "1", Map.of("id", 1L, "v", "b"))));
        assertEquals("new", store.findById("t_a", "seed").orElseThrow().get("v"));
        assertEquals(2, store.findAll("t_a").size());
        assertEquals(1, store.findAll("t_b").size());
        assertEquals(2L, store.versionOf("t_a", "seed"));

        // 跨模型原子性：最后一条重复插入失败 → 前面所有操作回滚
        assertThrows(IllegalArgumentException.class, () -> store.batch(List.of(
                RecordOperation.insert("t_a", "2", Map.of("id", 2L, "v", "x")),
                RecordOperation.delete("t_a", "seed"),
                RecordOperation.insert("t_b", "1", Map.of("id", 1L, "v", "dup")))));
        assertTrue(store.findById("t_a", "2").isEmpty(), "失败批次的插入被回滚");
        assertEquals("new", store.findById("t_a", "seed").orElseThrow().get("v"), "失败批次的删除被回滚");

        // 重启后与磁盘一致
        FileRecordStore reloaded = new FileRecordStore(dir);
        assertEquals("new", reloaded.findById("t_a", "seed").orElseThrow().get("v"));
        assertFalse(reloaded.findById("t_a", "2").isPresent());
        assertEquals(1, reloaded.findAll("t_b").size());

        // 下推索引在批次后保持正确
        assertEquals(1, reloaded.find("t_a", RecordQuery.none().withFilter("v", "new")).size());
    }

    @Test
    void inMemoryStoreBatchRollsBackOnFailure() {
        InMemoryRecordStore store = new InMemoryRecordStore();
        store.insert("t_a", "1", Map.of("id", 1L, "v", "a"));
        assertThrows(IllegalArgumentException.class, () -> store.batch(List.of(
                RecordOperation.update("t_a", "1", Map.of("id", 1L, "v", "changed")),
                RecordOperation.insert("t_a", "1", Map.of("id", 1L, "v", "dup")))));
        assertEquals("a", store.findById("t_a", "1").orElseThrow().get("v"), "失败批次的更新被回滚");
        assertEquals(1L, store.versionOf("t_a", "1"));
    }

    @Test
    void jdbcStoreBatchCommitsAndRollsBackInTransaction(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl("jdbc:hsqldb:file:" + dir.resolve("hfdb_batch").toAbsolutePath().toString()
                .replace('\\', '/') + ";shutdown=true");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcRecordStore store = new JdbcRecordStore(ds);
        store.batch(List.of(
                RecordOperation.insert("t_a", "1", Map.of("id", 1L, "v", "a")),
                RecordOperation.insert("t_a", "2", Map.of("id", 2L, "v", "b"))));
        assertEquals(2, store.findAll("t_a").size());

        // 主键冲突触发事务回滚：前面的插入一并撤销
        assertThrows(IllegalArgumentException.class, () -> store.batch(List.of(
                RecordOperation.insert("t_a", "3", Map.of("id", 3L, "v", "c")),
                RecordOperation.insert("t_a", "1", Map.of("id", 1L, "v", "dup")))));
        assertTrue(store.findById("t_a", "3").isEmpty(), "事务回滚撤销失败批次全部写入");

        // 回滚后索引表仍一致：下推结果正确
        assertEquals(0, store.find("t_a", RecordQuery.none().withFilter("v", "c")).size());
        assertEquals(1, store.find("t_a", RecordQuery.none().withFilter("v", "a")).size());
    }
}
