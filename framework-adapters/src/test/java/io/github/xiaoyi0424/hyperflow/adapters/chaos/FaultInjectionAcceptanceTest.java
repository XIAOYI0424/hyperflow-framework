package io.github.xiaoyi0424.hyperflow.adapters.chaos;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.action.crud.PageResult;
import io.github.xiaoyi0424.hyperflow.adapters.cache.InMemoryCachePort;
import io.github.xiaoyi0424.hyperflow.control.chaos.FaultInjector;
import io.github.xiaoyi0424.hyperflow.adapters.outbox.InMemoryOutboxPort;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.cache.ResilientCache;
import io.github.xiaoyi0424.hyperflow.stability.circuit.CircuitBreakerStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.killswitch.KillSwitch;
import io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.ratelimit.RateLimitStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 7 项故障注入验收：验证降级/隔离行为，且业务代码（BusinessHandler）零改动。
 */
class FaultInjectionAcceptanceTest {

    private FaultInjector injector;
    private InMemoryCachePort cachePort;
    private InMemoryOutboxPort outbox;
    private CollectingAuditSink audit;
    private ExecutionPlan plan;
    private CrudEngine crud;

    @BeforeEach
    void setUp() {
        injector = new FaultInjector();
        cachePort = new InMemoryCachePort();
        outbox = new InMemoryOutboxPort();
        audit = new CollectingAuditSink();
        plan = new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 60,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required())));
        crud = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
    }

    private StabilityPipeline fullPipeline(String action, KillSwitch sw) {
        return new StabilityPipeline(List.of(
                new TimeoutStage(1, TimeUnit.SECONDS, 1),
                new BulkheadStage(new BulkheadRegistry(2), BizContext::tenantId, 0, 2),
                sw,
                new RateLimitStage(1000, 1, 0, 4),
                IdempotencyStage.byRequestId(5),
                new AuditStage(action, audit, 9)));
    }

    /** 纯业务 handler，全程零改动。 */
    private final BusinessHandler<Cmd, String> businessHandler = (cmd, ctx) -> {
        injector.check(FaultInjector.DB_SLOW);
        injector.check(FaultInjector.DOWNSTREAM_TIMEOUT);
        crud.create(plan, Map.of("id", cmd.id(), "owner_user_id", ctx.userId(), "amount", cmd.amount()), ctx);
        outbox.append(new OutboxMessage("evt-" + ctx.requestId(), "order", "OrderCreated",
                Map.of("id", cmd.id())));
        return "ok-" + cmd.id();
    };

    @Test
    void inject1RedisDown_degradesToLoaderWithoutBusinessChange() {
        ResilientCache rc = new ResilientCache(cachePort, 60, 5);
        assertEquals("v", rc.getOrLoad("k", () -> "v"));
        injector.inject(FaultInjector.REDIS_DOWN);
        cachePort.setDown(true);
        assertEquals("v2", rc.getOrLoad("k2", () -> "v2"));
        assertEquals(1, rc.fallbackCount());
    }

    @Test
    void inject2MqDown_outboxRetainsAndRedelivers() {
        KillSwitch sw = new KillSwitch("order.create", 3);
        StabilityPipeline pipeline = fullPipeline("order.create", sw);
        AtomicInteger published = new AtomicInteger();
        OutboxRelay relay = new OutboxRelay(outbox, msg -> {
            injector.check(FaultInjector.MQ_DOWN);
            published.incrementAndGet();
        });
        BizContext ctx = new BizContext("t1", "alice", "", "r1", Map.of("hf.dataPerm", "self"));
        assertEquals("ok-1", pipeline.execute(new Cmd(1L, 10), ctx, businessHandler));
        assertEquals(1, outbox.pendingSize());

        injector.inject(FaultInjector.MQ_DOWN);
        assertEquals(0, relay.drainOnce());
        assertEquals(1, outbox.pendingSize(), "MQ 不可用不丢消息");

        injector.recover(FaultInjector.MQ_DOWN);
        assertEquals(1, relay.drainOnce());
        assertEquals(1, published.get());
        assertEquals(0, outbox.pendingSize());
    }

    @Test
    void inject3DownstreamTimeout_metByTimeoutBudgetOrFallback() {
        CircuitBreakerStage cb = new CircuitBreakerStage(1, 50, e -> "fallback", 1);
        injector.inject(FaultInjector.DOWNSTREAM_TIMEOUT);
        assertEquals("fallback", cb.execute(new Cmd(1L, 10), BizContext.anonymous(),
                (c, x) -> businessHandler.handle(c, x)));
        assertEquals(CircuitBreakerStage.State.OPEN, cb.state());
    }

    @Test
    void inject4DbSlow_timeoutStageFailsFast() {
        StabilityPipeline pipeline = fullPipeline("order.create", new KillSwitch("order.create", 3));
        // 用极短超时预算模拟慢查询触发超时
        StabilityPipeline tight = new StabilityPipeline(List.of(new TimeoutStage(1, TimeUnit.NANOSECONDS, 1)));
        BizContext ctx = new BizContext("t1", "alice", "", "r4", Map.of("hf.dataPerm", "self"));
        assertThrows(BizException.class, () -> tight.execute(new Cmd(1L, 10), ctx, businessHandler));
    }

    @Test
    void inject5MetadataDown_failStaticKeepsPlan() {
        ExecutionPlanStore store = new InMemoryExecutionPlanStore();
        store.put(plan);
        injector.inject(FaultInjector.METADATA_DOWN);
        assertFalse(store.refresh("Order", name -> {
            injector.check(FaultInjector.METADATA_DOWN);
            return plan;
        }));
        assertEquals(1, store.latest("Order").orElseThrow().version(), "沿用本地执行计划");
    }

    @Test
    void inject6TenantSpike_isolatedByBulkheadAndRateLimit() {
        KillSwitch sw = new KillSwitch("order.create", 3);
        StabilityPipeline pipeline = fullPipeline("order.create", sw);
        BulkheadRegistry registry = new BulkheadRegistry(1);
        BulkheadStage bulkhead = new BulkheadStage(registry, BizContext::tenantId, 0, 1);
        // 占满 t1 的舱壁
        StabilityPipeline hold = new StabilityPipeline(List.of(bulkhead));
        AtomicInteger done = new AtomicInteger();
        Thread t = new Thread(() -> hold.execute(new Cmd(9L, 1), BizContext.of("t1", "a", "", "h"),
                (c, x) -> { sleep(250); done.incrementAndGet(); return "held"; }));
        t.start();
        sleep(50);
        assertThrows(BizException.class, () -> bulkhead.execute(new Cmd(10L, 1),
                BizContext.of("t1", "b", "", "s"), (c, x) -> "blocked"));
        assertEquals("ok-11", pipeline.execute(new Cmd(11L, 1),
                new BizContext("t2", "c", "", "o", Map.of("hf.dataPerm", "self")), businessHandler),
                "其他租户不受影响");
        try {
            t.join(2000);
        } catch (InterruptedException ignored) {
        }
    }

    @Test
    void inject7ModuleRelease_killSwitchDisablesOnlyTargetAction() {
        KillSwitch sw = new KillSwitch("order.create", 3);
        StabilityPipeline pipeline = fullPipeline("order.create", sw);
        BizContext ctx = new BizContext("t1", "alice", "", "r7", Map.of("hf.dataPerm", "self"));
        assertEquals("ok-1", pipeline.execute(new Cmd(1L, 10), ctx, businessHandler));
        injector.inject(FaultInjector.MODULE_RELEASE);
        sw.disable("order.create");
        assertThrows(BizException.class, () -> pipeline.execute(new Cmd(2L, 10), ctx, businessHandler));
        assertEquals(1, audit.events().size(), "审计仅记录实际执行的动作");
    }

    @Test
    void idempotencyAndAuditAndPaginationWorkTogether() {
        KillSwitch sw = new KillSwitch("order.create", 3);
        StabilityPipeline pipeline = fullPipeline("order.create", sw);
        BizContext ctx = new BizContext("t1", "alice", "", "same-req", Map.of("hf.dataPerm", "self"));
        assertEquals("ok-1", pipeline.execute(new Cmd(1L, 10), ctx, businessHandler));
        assertEquals("ok-1", pipeline.execute(new Cmd(1L, 10), ctx, businessHandler), "重复请求幂等");
        assertEquals(1, audit.events().size(), "仅执行一次审计");

        for (long i = 2; i <= 5; i++) {
            crud.create(plan, Map.of("id", i, "owner_user_id", "alice", "amount", i), ctx);
        }
        PageResult page = crud.page(plan, ctx, 2, 2);
        assertEquals(5, page.total());
        assertEquals(2, page.records().size());
        assertEquals(3, page.totalPages());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private record Cmd(Long id, int amount) implements Command {
    }
}
