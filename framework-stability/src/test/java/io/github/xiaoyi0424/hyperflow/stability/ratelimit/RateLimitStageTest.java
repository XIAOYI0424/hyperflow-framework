package io.github.xiaoyi0424.hyperflow.stability.ratelimit;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RateLimitStageTest {

    @Test
    void enforcesTokenBucketAndFailsFast() {
        RateLimitStage stage = new RateLimitStage(2.0, 3, 0, 1);
        assertEquals("ok", stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok"));
        assertEquals("ok", stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok"));
        BizException ex = assertThrows(BizException.class,
                () -> stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok"));
        assertEquals(StabilityErrorCode.RATE_LIMITED.code(), ex.errorCode().code());
    }

    @Test
    void isolatesTenants() {
        RateLimitStage stage = new RateLimitStage(1.0, 1, 0, 1);
        assertEquals("ok", stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok"));
        assertThrows(BizException.class,
                () -> stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok"));
        assertEquals("ok", stage.execute(new Cmd(), BizContext.of("t2", "u", "", ""), (c, x) -> "ok"));
    }

    private record Cmd() implements Command {
    }
}
