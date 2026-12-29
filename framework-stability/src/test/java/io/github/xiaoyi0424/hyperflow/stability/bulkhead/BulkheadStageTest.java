package io.github.xiaoyi0424.hyperflow.stability.bulkhead;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BulkheadStageTest {

    @Test
    void tenantSpikeDoesNotAffectOtherTenants() throws Exception {
        BulkheadRegistry registry = new BulkheadRegistry(1);
        BulkheadStage stage = BulkheadStage.perTenant(registry, 0, 1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch held = new CountDownLatch(1);
        try {
            Future<?> blocked = pool.submit(() -> stage.execute(new Cmd(),
                    BizContext.of("t1", "u1", "", ""), (c, x) -> {
                        held.countDown();
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException ignored) {
                        }
                        return "done";
                    }));
            held.await(2, TimeUnit.SECONDS);

            BizException rejected = assertThrows(BizException.class,
                    () -> stage.execute(new Cmd(), BizContext.of("t1", "u2", "", ""), (c, x) -> "should fail"));
            assertEquals(StabilityErrorCode.BULKHEAD_FULL, rejected.errorCode());

            String otherTenant = stage.execute(new Cmd(), BizContext.of("t2", "u3", "", ""), (c, x) -> "ok");
            assertEquals("ok", otherTenant, "其他租户不受影响");
            assertEquals("done", blocked.get(2, TimeUnit.SECONDS));
            assertEquals(2, registry.groupCount());
        } finally {
            pool.shutdownNow();
        }
    }

    private record Cmd() implements Command {
    }
}
