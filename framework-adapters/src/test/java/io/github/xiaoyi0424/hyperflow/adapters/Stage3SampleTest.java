package io.github.xiaoyi0424.hyperflow.adapters;

import io.github.xiaoyi0424.hyperflow.action.async.AcceptExecuteDispatcher;
import io.github.xiaoyi0424.hyperflow.action.auth.JwtTokenService;
import io.github.xiaoyi0424.hyperflow.action.auth.RbacAuthorizer;
import io.github.xiaoyi0424.hyperflow.action.workflow.WorkflowDefinition;
import io.github.xiaoyi0424.hyperflow.action.workflow.WorkflowEngine;
import io.github.xiaoyi0424.hyperflow.adapters.auth.HeaderTokenVerifier;
import io.github.xiaoyi0424.hyperflow.adapters.eventbus.InMemoryEventBus;
import io.github.xiaoyi0424.hyperflow.adapters.outbox.InMemoryOutboxPort;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 3 高并发下单样例：受理/执行分离 + Outbox + 幂等 + 舱壁 + 事件总线 + 工作流 + 认证。
 */
class Stage3SampleTest {

    @Test
    void fullOrderPipelineWithAllStage3Capabilities() {
        InMemoryOutboxPort outbox = new InMemoryOutboxPort();
        InMemoryEventBus bus = new InMemoryEventBus(2);
        AtomicInteger ordersPlaced = new AtomicInteger();
        bus.subscribe("OrderCreated", e -> ordersPlaced.incrementAndGet());

        List<StabilityStage> acceptStages = List.of(
                new TimeoutStage(500, TimeUnit.MILLISECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(50), 100, 2),
                IdempotencyStage.byRequestId(3));
        List<StabilityStage> executeStages = List.of(
                new TimeoutStage(1, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(50), 100, 2));

        AcceptExecuteDispatcher dispatcher = new AcceptExecuteDispatcher(
                acceptStages, executeStages, outbox, bus);

        // 认证 + RBAC
        JwtTokenService jwt = new JwtTokenService("secret", 3600);
        RbacAuthorizer rbac = new RbacAuthorizer();
        rbac.grant("buyer", "order.create");
        Identity identity = new Identity("alice", "t1", Set.of("buyer"), Set.of());
        String jwtString = jwt.issue(identity);
        Identity verified = new HeaderTokenVerifier(jwt).verify("Bearer " + jwtString).orElseThrow();
        assertTrue(rbac.hasPermission(verified, "order.create"));

        BizContext ctx = new BizContext(verified.userId(), verified.tenantId(), "", "req-100", Map.of());

        // 受理：写 Outbox 并快速返回受理凭据
        String receipt = dispatcher.accept("order.create", new PlaceOrder(10, 99), ctx,
                (cmd, c) -> "accepted");
        assertNotNull(receipt);
        assertEquals("ACCEPTED", dispatcher.receiptStatus(receipt));
        assertEquals(1, outbox.pendingSize());

        // 重复受理被幂等拦截：不新增 Outbox 消息
        dispatcher.accept("order.create", new PlaceOrder(10, 99), ctx, (cmd, c) -> "accepted");
        assertEquals(1, outbox.pendingSize(), "重复请求不新增待投消息");

        // OutboxRelay 投递 → 事件总线 → 业务执行
        OutboxRelay relay = new OutboxRelay(outbox, msg ->
                bus.publish(new DomainEvent(msg.id(), "OrderCreated", msg.id(), msg.payload())));
        assertEquals(1, relay.drainOnce());
        assertEquals(1, ordersPlaced.get(), "事件仅被消费一次");
    }

    @Test
    void workflowAndEventBusIntegration() {
        InMemoryEventBus bus = new InMemoryEventBus();
        AtomicInteger notified = new AtomicInteger();
        bus.subscribe("WorkflowCompleted", e -> notified.incrementAndGet());

        WorkflowEngine engine = new WorkflowEngine(bus);
        engine.registerDefinition(new WorkflowDefinition("refund", List.of(
                WorkflowDefinition.Node.approval("n1", "审核",
                        WorkflowDefinition.ApprovalMode.ANY, List.of("auditor")))));
        String id = engine.start("refund", BizContext.of("t1", "alice", "", "r1"));
        engine.approve(id, "auditor", true, BizContext.of("t1", "alice", "", "r2"));
        assertEquals(WorkflowEngine.Status.COMPLETED, engine.status(id));
        assertEquals(1, notified.get());
    }

    private record PlaceOrder(long orderId, int amount) implements Command {
    }
}
