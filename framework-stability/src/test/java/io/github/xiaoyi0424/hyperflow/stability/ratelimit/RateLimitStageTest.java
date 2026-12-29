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

    @Test
    void warmUpLimitsColdStartBurst() {
        // 预热因子 3、窗口 1000ms：初始容量 = stableQps/3，冷启动连发会提前触限
        RateLimitStage stage = new RateLimitStage(3.0, 3, 1000, 1);
        int passed = 0;
        for (int i = 0; i < 5; i++) {
            try {
                stage.execute(new Cmd(), BizContext.of("t1", "u", "", ""), (c, x) -> "ok");
                passed++;
            } catch (BizException ignored) {
            }
        }
        assertTrue(passed <= 2, "冷启动容量受预热因子限制，实际通过=" + passed);
    }

    @Test
    void rejectsInvalidConfig() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimitStage(0, 3, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new RateLimitStage(10, 0, 0, 1));
    }

    private record Cmd() implements Command {
    }
}
