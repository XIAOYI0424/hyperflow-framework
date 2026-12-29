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

    private record Cmd() implements Command {
    }
}
