package io.github.xiaoyi0424.hyperflow.stability.pipeline;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 稳定性管道装配器：按显式 order 编排 StabilityStage，外层包裹纯业务 handler。
 *
 * <p>阶段 0 提供最小可运行的编排内核；P0~P2 具体阶段（超时/舱壁/限流/熔断/幂等等）
 * 在后续阶段以 StabilityStage 实现逐个加入，业务代码始终不变。
 */
public final class StabilityPipeline {
    private final List<StabilityStage> stages;

    public StabilityPipeline(List<StabilityStage> stages) {
        Objects.requireNonNull(stages, "stages");
        List<StabilityStage> sorted = new ArrayList<>(stages);
        sorted.sort(Comparator.comparingInt(StabilityStage::order));
        this.stages = List.copyOf(sorted);
    }

    public List<StabilityStage> stages() {
        return stages;
    }

    public <C extends Command, R> R execute(C command, BizContext context, BusinessHandler<C, R> handler) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(handler, "handler");
        return invoke(0, command, context, handler);
    }

    private <C extends Command, R> R invoke(int index, C command, BizContext context, BusinessHandler<C, R> handler) {
        if (index == stages.size()) {
            return handler.handle(command, context);
        }
        StabilityStage stage = stages.get(index);
        PipelineNext<C, R> next = (c, ctx) -> invoke(index + 1, c, ctx, handler);
        return stage.execute(command, context, next);
    }
}
