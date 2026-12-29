package io.github.xiaoyi0424.hyperflow.action;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ActionRegistryTest {

    @Test
    void registeredActionRunsThroughPipeline() {
        StringBuilder trace = new StringBuilder();
        StabilityStage audit = new StabilityStage() {
            @Override
            public String name() {
                return "audit";
            }

            @Override
            public int order() {
                return 1;
            }

            @Override
            public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
                trace.append("audit:");
                return next.proceed(command, context);
            }
        };
        ActionRegistry registry = new ActionRegistry(new StabilityPipeline(List.of(audit)));
        registry.register("ping", (BusinessHandler<Ping, String>) (cmd, ctx) -> "pong:" + cmd.value());

        String result = registry.execute("ping", new Ping("x"), BizContext.anonymous());

        assertEquals("pong:x", result);
        assertEquals("audit:", trace.toString());
    }

    @Test
    void unknownActionThrows() {
        ActionRegistry registry = new ActionRegistry(new StabilityPipeline(List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> registry.execute("missing", new Ping("x"), BizContext.anonymous()));
    }

    private record Ping(String value) implements Command {
    }
}
