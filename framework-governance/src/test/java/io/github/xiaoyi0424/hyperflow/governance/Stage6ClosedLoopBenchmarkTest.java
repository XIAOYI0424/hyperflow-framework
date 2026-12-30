package io.github.xiaoyi0424.hyperflow.governance;

import io.github.xiaoyi0424.hyperflow.action.ActionRegistry;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.config.PushConfigCenter;
import io.github.xiaoyi0424.hyperflow.adapters.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.ratelimit.RateLimitStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 6.4 同业务闭环基准（纯 JDK 内核部分）：
 * 声明模型 → 写纯 BusinessHandler → 压测 → 配置中心热更新改需求 → 复测，
 * 验证业务代码零改动下 SLO 保持与一键回滚。
 */
class Stage6ClosedLoopBenchmarkTest {

    private static final int SAMPLES = 300;

    private record CreateOrderCommand(String sku, int quantity, BigDecimal amount) implements Command {
    }

    private record OrderCreated(String orderId, String tenantId, String userId, BigDecimal amount) {
    }

    @Test
    void sameOrderModuleClosedLoopMeetsSloBeforeAndAfterHotReload() {
        // ① 声明模型 → 版本化 ExecutionPlan → 自动 CRUD 与权限注入
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Order", 1, true,
                "owner_user_id", 0, List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
        new InMemoryExecutionPlanStore().put(plan);
        CrudEngine crud = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        BizContext alice = new BizContext("t1", "alice", "", "seed-1",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        Map<String, Object> created = crud.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice", "amount", 99, "internal_note", "secret"), alice);
        assertEquals("t1", created.get("tenant_id"));

        // ② 纯 BusinessHandler（零框架注解/零基础设施依赖），按策略装配管道
        CollectingAuditSink audit = new CollectingAuditSink();
        PushConfigCenter config = new PushConfigCenter();
        int v1 = config.push(Map.of("rateLimit.stableQps", "1000", "timeout.budgetMs", "200"));
        int v2 = config.push(Map.of("rateLimit.stableQps", "1500", "timeout.budgetMs", "150"));
        assertEquals(v1 + 1, v2);
        assertEquals("1500", config.get("rateLimit.stableQps").orElseThrow());
        assertTrue(config.rollbackTo(v1), "支持按版本一键回滚");
        assertEquals("1000", config.get("rateLimit.stableQps").orElseThrow());

        io.github.xiaoyi0424.hyperflow.spi.BusinessHandler<CreateOrderCommand, OrderCreated> handler =
                (cmd, ctx) -> {
                    if (cmd.quantity() <= 0) {
                        throw new IllegalArgumentException("quantity must be positive");
                    }
                    return new OrderCreated(UUID.randomUUID().toString(), ctx.tenantId(), ctx.userId(), cmd.amount());
                };

        // ③ 压测基线
        MetricsRegistry baseline = benchmark(handler, audit,
                Double.parseDouble(config.get("rateLimit.stableQps").orElseThrow()),
                Long.parseLong(config.get("timeout.budgetMs").orElseThrow()), "baseline");
        assertEquals(0.0, baseline.snapshot().get("errorRate"));
        assertTrue(((Number) baseline.snapshot().get("p99Ms")).longValue() < 200,
                "基线 P99 应满足 SLO: " + baseline.snapshot());

        // ④ 改需求：配置中心 Push 热更新（限流阈值 + 超时预算），业务 handler 零改动
        config.push(Map.of("rateLimit.stableQps", "1500", "timeout.budgetMs", "150"));
        MetricsRegistry hotReload = benchmark(handler, audit,
                Double.parseDouble(config.get("rateLimit.stableQps").orElseThrow()),
                Long.parseLong(config.get("timeout.budgetMs").orElseThrow()), "after-hot-reload");
        assertEquals(0.0, hotReload.snapshot().get("errorRate"));
        assertTrue(((Number) hotReload.snapshot().get("p99Ms")).longValue() < 200,
                "热更新后 P99 应满足 SLO: " + hotReload.snapshot());

        // ⑤ 一键回滚后复测
        assertTrue(config.rollbackTo(v1));
        MetricsRegistry afterRollback = benchmark(handler, audit,
                Double.parseDouble(config.get("rateLimit.stableQps").orElseThrow()),
                Long.parseLong(config.get("timeout.budgetMs").orElseThrow()), "after-rollback");
        assertEquals(0.0, afterRollback.snapshot().get("errorRate"));
        assertEquals(SAMPLES * 3, audit.events().size(), "每次执行均审计留痕");
    }

    private static MetricsRegistry benchmark(
            io.github.xiaoyi0424.hyperflow.spi.BusinessHandler<CreateOrderCommand, OrderCreated> handler,
            CollectingAuditSink audit, double stableQps, long timeoutMs, String label) {
        StabilityPipeline pipeline = new StabilityPipeline(List.<StabilityStage>of(
                new TimeoutStage(timeoutMs, TimeUnit.MILLISECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(16), 50, 2),
                new RateLimitStage(stableQps, 3, 30_000, 3),
                IdempotencyStage.byRequestId(4),
                new AuditStage("order.create", audit, 5)));
        ActionRegistry registry = new ActionRegistry(pipeline);
        registry.register("order.create", handler);
        MetricsRegistry metrics = new MetricsRegistry();
        long start = System.nanoTime();
        for (int i = 0; i < SAMPLES; i++) {
            long t0 = System.nanoTime();
            boolean error = false;
            try {
                Object result = registry.execute("order.create",
                        new CreateOrderCommand("sku-1", 1, new BigDecimal("12.50")),
                        BizContext.of("t1", "alice", "", label + "-" + i));
                assertNotNull(result);
            } catch (RuntimeException e) {
                error = true;
            }
            metrics.record((System.nanoTime() - t0) / 1_000_000L, error);
        }
        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
        System.out.printf("[Stage6Benchmark] %s n=%d p99=%dms qps=%.0f errorRate=%.2f%n",
                label, SAMPLES, ((Number) metrics.snapshot().get("p99Ms")).longValue(),
                SAMPLES / (elapsedMs / 1000.0), (Double) metrics.snapshot().get("errorRate"));
        return metrics;
    }
}
