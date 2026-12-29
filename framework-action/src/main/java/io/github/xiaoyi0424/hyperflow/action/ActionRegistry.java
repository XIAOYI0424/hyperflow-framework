package io.github.xiaoyi0424.hyperflow.action;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 业务动作注册表：将动作名映射到纯 BusinessHandler，并通过稳定性管道统一执行。
 * 业务开发者只注册实现，不接触管道细节。
 */
public final class ActionRegistry {
    private final Map<String, BusinessHandler<?, ?>> handlers = new ConcurrentHashMap<>();
    private final StabilityPipeline pipeline;

    public ActionRegistry(StabilityPipeline pipeline) {
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
    }

    public <C extends Command, R> void register(String actionName, BusinessHandler<C, R> handler) {
        Objects.requireNonNull(actionName, "actionName");
        Objects.requireNonNull(handler, "handler");
        handlers.put(actionName, handler);
    }

    @SuppressWarnings("unchecked")
    public <C extends Command, R> R execute(String actionName, C command, BizContext context) {
        BusinessHandler<C, R> handler = (BusinessHandler<C, R>) handlers.get(actionName);
        if (handler == null) {
            throw new IllegalArgumentException("Unknown action: " + actionName);
        }
        return pipeline.execute(command, context, handler);
    }
}
