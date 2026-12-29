package io.github.xiaoyi0424.hyperflow.stability.idempotency;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IdempotencyStageTest {

    @Test
    void duplicateRequestDoesNotReExecuteBusiness() {
        IdempotencyStage stage = IdempotencyStage.byRequestId(1);
        AtomicInteger calls = new AtomicInteger();
        BizContext ctx = BizContext.of("t1", "u1", "", "req-1");

        String first = stage.execute(new Cmd(), ctx, (c, x) -> "result-" + calls.incrementAndGet());
        String second = stage.execute(new Cmd(), ctx, (c, x) -> "result-" + calls.incrementAndGet());

        assertEquals(first, second);
        assertEquals(1, calls.get());
        assertEquals(1, stage.dedupSize());
    }

    @Test
    void concurrentDuplicateRequestsExecuteOnce() throws Exception {
        IdempotencyStage stage = IdempotencyStage.byRequestId(1);
        AtomicInteger calls = new AtomicInteger();
        BizContext ctx = BizContext.of("t1", "u1", "", "concurrent-key");
        int threads = 12;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    start.await();
                    stage.execute(new Cmd(), ctx, (c, x) -> "r-" + calls.incrementAndGet());
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, calls.get(), "并发同键仅执行一次业务");
    }

    private record Cmd() implements Command {
    }
}
