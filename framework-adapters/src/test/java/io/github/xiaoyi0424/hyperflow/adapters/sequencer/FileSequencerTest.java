package io.github.xiaoyi0424.hyperflow.adapters.sequencer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 AG 验收：FileSequencer 持久化序列单调递增、重启不回退；InMemorySequencer 语义一致。 */
class FileSequencerTest {

    @Test
    void sequencesAreMonotonicAndPersistAcrossInstances(@TempDir Path dir) {
        Path file = dir.resolve("sequencer").resolve("sequences.dat");
        FileSequencer first = new FileSequencer(file);
        assertEquals(1L, first.next("quiz.question"));
        assertEquals(2L, first.next("quiz.question"));
        assertEquals(1L, first.next("quiz.exam"));
        assertEquals(2L, first.current("quiz.question"));
        assertEquals(0L, first.current("quiz.unknown"));

        FileSequencer reloaded = new FileSequencer(file);
        assertEquals(2L, reloaded.current("quiz.question"), "重启后从文件恢复水位");
        assertEquals(3L, reloaded.next("quiz.question"), "重启后继续递增不重复");
        assertEquals(1L, reloaded.current("quiz.exam"), "各序列独立计数");
    }

    @Test
    void concurrentNextValuesAreUniqueAndContiguous(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sequences.dat");
        FileSequencer sequencer = new FileSequencer(file);
        int threads = 6;
        int perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<AtomicLong>> futures = new java.util.ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    AtomicLong sum = new AtomicLong();
                    for (int i = 0; i < perThread; i++) {
                        sum.addAndGet(sequencer.next("s"));
                    }
                    return sum;
                }));
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
            long total = 0;
            for (java.util.concurrent.Future<AtomicLong> f : futures) {
                total += f.get().get();
            }
            assertEquals(threads * perThread, sequencer.current("s"));
            assertEquals((long) (threads * perThread) * (threads * perThread + 1) / 2, total,
                    "取值 1..N 唯一且连续");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void inMemorySequencerMatchesContract() {
        InMemorySequencer sequencer = new InMemorySequencer();
        assertEquals(1L, sequencer.next("a"));
        assertEquals(2L, sequencer.next("a"));
        assertEquals(1L, sequencer.next("b"));
        assertEquals(2L, sequencer.current("a"));
        assertEquals(0L, sequencer.current("c"));
    }
}
