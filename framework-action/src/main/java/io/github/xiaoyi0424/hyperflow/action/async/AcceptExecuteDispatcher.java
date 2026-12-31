package io.github.xiaoyi0424.hyperflow.action.async;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.EventBus;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 受理(Accept)/执行(Execute)分离：
 * 入口只做校验+幂等落单+写 Outbox 并快速返回受理凭据；真正业务由执行端独立处理，
 * 两段有各自的稳定性管道与超时预算，避免长链路把连接耗尽导致雪崩。
 */
public final class AcceptExecuteDispatcher {
    private final StabilityPipeline acceptPipeline;
    private final StabilityPipeline executePipeline;
    private final OutboxPort outbox;
    private final EventBus eventBus;
    private final Map<String, String> receipts = new ConcurrentHashMap<>();

    public AcceptExecuteDispatcher(List<StabilityStage> acceptStages, List<StabilityStage> executeStages,
                                   OutboxPort outbox, EventBus eventBus) {
        this.acceptPipeline = new StabilityPipeline(acceptStages);
        this.executePipeline = new StabilityPipeline(executeStages);
        this.outbox = outbox;
        this.eventBus = eventBus;
    }

    public <C extends io.github.xiaoyi0424.hyperflow.domain.command.Command, R> String accept(
            String action, C command, BizContext ctx, BusinessHandler<C, R> handler) {
        return acceptPipeline.execute(command, ctx, (c, x) -> {
            String receiptId = x.requestId() != null && !x.requestId().isBlank()
                    ? x.requestId() : UUID.randomUUID().toString();
            receipts.putIfAbsent(receiptId, "ACCEPTED");
            outbox.append(new OutboxMessage(receiptId, action + ".execute", "AcceptReceipt",
                    Map.of("action", action, "tenantId", x.tenantId(), "userId", x.userId())));
            return receiptId;
        });
    }

    /** 执行端：由 OutboxRelay/消费者调用，使用独立管道执行纯业务。 */
    public <C extends io.github.xiaoyi0424.hyperflow.domain.command.Command, R> R execute(
            String action, C command, BizContext ctx, BusinessHandler<C, R> handler) {
        return executePipeline.execute(command, ctx, handler);
    }

    public String receiptStatus(String receiptId) {
        return receipts.get(receiptId);
    }
}
