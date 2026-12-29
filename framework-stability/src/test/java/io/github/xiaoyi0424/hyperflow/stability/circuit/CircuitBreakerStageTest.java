package io.github.xiaoyi0424.hyperflow.stability.circuit;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.stability.circuit.CircuitBreakerStage.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CircuitBreakerStageTest {

    @Test
    void tripsToOpenAndUsesFallbackThenRecovers() {
        CircuitBreakerStage stage = new CircuitBreakerStage(2, 10,
                e -> "fallback", 1);
        BizContext ctx = BizContext.anonymous();

        assertEquals("fallback", stage.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("down"); }));
        assertEquals("fallback", stage.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("down"); }));
        assertEquals(State.OPEN, stage.state());

        // Open 期间不发往下游
        assertEquals("fallback", stage.execute(new Cmd(), ctx, (c, x) -> "should-not-run"));
        assertEquals(State.OPEN, stage.state());
    }

    @Test
    void closedPassesThrough() {
        CircuitBreakerStage stage = new CircuitBreakerStage(3, 100, null, 1);
        assertEquals("ok", stage.execute(new Cmd(), BizContext.anonymous(), (c, x) -> "ok"));
        assertEquals(State.CLOSED, stage.state());
    }

    @Test
    void halfOpenProbeSuccessClosesCircuit() throws Exception {
        CircuitBreakerStage stage = new CircuitBreakerStage(1, 30, e -> "fallback", 1);
        BizContext ctx = BizContext.anonymous();
        assertEquals("fallback", stage.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("down"); }));
        assertEquals(State.OPEN, stage.state());

        Thread.sleep(50); // 等待冷却窗口
        assertTrue(stage.execute(new Cmd(), ctx, (c, x) -> "ok") instanceof String s && s.equals("ok"));
        assertEquals(State.CLOSED, stage.state(), "半开探测成功应恢复 Closed");
    }

    @Test
    void halfOpenProbeFailureReopensCircuit() throws Exception {
        CircuitBreakerStage stage = new CircuitBreakerStage(1, 30, e -> "fallback", 1);
        BizContext ctx = BizContext.anonymous();
        stage.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("down"); });
        Thread.sleep(50);
        assertEquals("fallback", stage.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("still down"); }));
        assertEquals(State.OPEN, stage.state(), "半开探测失败应退回 Open");
    }

    private record Cmd() implements Command {
    }
}
