package io.github.xiaoyi0424.hyperflow.stability;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StabilityPipelineTest {

    @Test
    void stagesExecuteInExplicitOrderAroundHandler() {
        List<String> trace = new ArrayList<>();
        StabilityStage outer = stage("outer", 1, trace);
        StabilityStage inner = stage("inner", 2, trace);
        StabilityPipeline pipeline = new StabilityPipeline(List.of(inner, outer));
        BusinessHandler<TestCommand, String> handler = (cmd, ctx) -> {
            trace.add("handler");
            return cmd.value() + "!";
        };

        String result = pipeline.execute(new TestCommand("hi"), BizContext.anonymous(), handler);

        assertEquals("hi!", result);
        assertEquals(List.of("outer:before", "inner:before", "handler", "inner:after", "outer:after"), trace);
        assertEquals(List.of("outer", "inner"), pipeline.stages().stream().map(StabilityStage::name).toList());
    }

    @Test
    void pipelineWithNoStagesCallsHandlerDirectly() {
        StabilityPipeline pipeline = new StabilityPipeline(List.of());
        String result = pipeline.execute(new TestCommand("ok"), BizContext.anonymous(),
                (cmd, ctx) -> cmd.value());
        assertEquals("ok", result);
    }

    private record TestCommand(String value) implements Command {
    }

    private static StabilityStage stage(String name, int order, List<String> trace) {
        return new StabilityStage() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int order() {
                return order;
            }

            @Override
            public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
                trace.add(name + ":before");
                R result = next.proceed(command, context);
                trace.add(name + ":after");
                return result;
            }
        };
    }
}
