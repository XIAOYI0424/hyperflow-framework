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

    private record Cmd() implements Command {
    }
}
