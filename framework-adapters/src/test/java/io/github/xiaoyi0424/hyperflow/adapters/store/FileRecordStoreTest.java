package io.github.xiaoyi0424.hyperflow.adapters.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FileRecordStoreTest {

    @Test
    void persistsAcrossInstancesAndRoundTripsTypes(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_order", "1", Map.of(
                "id", 1L,
                "tenant_id", "t1",
                "owner_user_id", "alice",
                "amount", 99.5,
                "paid", true,
                "note", "含\t制表符;与逗号,的值"));
        store.insert("t_order", "2", Map.of(
                "id", 2L, "tenant_id", "t1", "owner_user_id", "bob", "amount", 10.0));

        // 新实例模拟进程重启，从磁盘加载
        FileRecordStore reloaded = new FileRecordStore(dir);
        List<Map<String, Object>> all = reloaded.findAll("t_order");
        assertEquals(2, all.size());
        Map<String, Object> r1 = reloaded.findById("t_order", "1").orElseThrow();
        assertEquals(1L, r1.get("id"));
        assertEquals("t1", r1.get("tenant_id"));
        assertEquals(99.5, r1.get("amount"));
        assertEquals(true, r1.get("paid"));
        assertEquals("含\t制表符;与逗号,的值", r1.get("note"));
    }

    @Test
    void supportsUpdateDeleteAndRejectsDuplicate(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) {
        FileRecordStore store = new FileRecordStore(dir);
        store.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertThrows(IllegalArgumentException.class,
                () -> store.insert("t_order", "1", Map.of("id", 1L, "amount", 20.0)));

        store.update("t_order", "1", Map.of("id", 1L, "amount", 30.0));
        assertEquals(30.0, new FileRecordStore(dir).findById("t_order", "1").orElseThrow().get("amount"));

        store.delete("t_order", "1");
        assertTrue(new FileRecordStore(dir).findById("t_order", "1").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> store.update("t_order", "missing", Map.of("id", 1L)));
        assertTrue(store.findAll("t_order").isEmpty());
    }

    @Test
    void concurrentInsertsAreAllPersistedWithoutLoss(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dir) throws Exception {
        FileRecordStore store = new FileRecordStore(dir);
        int threads = 8;
        int perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        long id = tid * 1000L + i;
                        store.insert("t_order", String.valueOf(id),
                                Map.of("id", id, "tenant_id", "t" + tid, "amount", (double) i));
                    }
                    return null;
                }));
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        FileRecordStore reloaded = new FileRecordStore(dir);
        List<Map<String, Object>> all = reloaded.findAll("t_order");
        assertEquals(threads * perThread, all.size(), "并发写入不丢记录");
        long distinctIds = all.stream().map(m -> m.get("id")).distinct().count();
        assertEquals(threads * perThread, distinctIds);
    }
}
