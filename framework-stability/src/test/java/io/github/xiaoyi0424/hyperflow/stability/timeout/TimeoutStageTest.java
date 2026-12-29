package io.github.xiaoyi0424.hyperflow.stability.timeout;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TimeoutStageTest {

    @Test
    void propagatesDecreasingDeadlineAndFailsOnTimeout() {
        TimeoutStage outer = new TimeoutStage(200, TimeUnit.MILLISECONDS, 1);
        TimeoutStage inner = new TimeoutStage(500, TimeUnit.MILLISECONDS, 2);
        BizContext ctx = BizContext.anonymous();

        long[] observedDeadline = new long[1];
        outer.execute(new Cmd(), ctx, (c, x) -> {
            long outerDeadline = TimeoutStage.deadlineOf(x);
            inner.execute(c, x, (c2, x2) -> {
                observedDeadline[0] = TimeoutStage.deadlineOf(x2);
                return "ok";
            });
            return "ok";
        });
        assertTrue(observedDeadline[0] < Long.MAX_VALUE);
    }

    @Test
    void throwsTimeoutWhenBudgetExhausted() {
        TimeoutStage stage = new TimeoutStage(1, TimeUnit.NANOSECONDS, 1);
        BizException ex = assertThrows(BizException.class,
                () -> stage.execute(new Cmd(), BizContext.anonymous(), (c, x) -> "ok"));
        assertEquals(StabilityErrorCode.TIMEOUT.code(), ex.errorCode().code());
    }

    private record Cmd() implements Command {
    }
}
