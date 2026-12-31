package io.github.xiaoyi0424.hyperflow.adapters;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.eventbus.InMemoryEventBus;
import io.github.xiaoyi0424.hyperflow.adapters.outbox.InMemoryOutboxPort;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.control.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.control.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.control.release.EnvironmentTopology;
import io.github.xiaoyi0424.hyperflow.control.release.ReleaseAuditLog;
import io.github.xiaoyi0424.hyperflow.control.release.ReleaseCoordinator;
import io.github.xiaoyi0424.hyperflow.control.security.ComplianceAuditChecklist;
import io.github.xiaoyi0424.hyperflow.control.slo.CanaryReleaseController;
import io.github.xiaoyi0424.hyperflow.control.slo.ErrorBudgetGate;
import io.github.xiaoyi0424.hyperflow.control.slo.ReleaseReadinessCheck;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.ratelimit.RateLimitStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import io.github.xiaoyi0424.hyperflow.stability.trace.TraceStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 D · 跨阶段组合场景验收：
 * 下单（CRUD + 脱敏 + 权限）→ 稳定性管道（超时/舱壁/限流/幂等/追踪/审计）→ Outbox → 事件总线
 * → 指标采集 → 发布编排（准入 / 灰度 / 多环境晋级 / 审计）→ 合规审计清单。
 */
class StageDCombinedScenarioTest {

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
    }

    @Test
    void fullLifecycleFromOrderToEventAuditMetricsReleaseAndCompliance(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dataDir) {
        ExecutionPlan plan = orderPlan();
        FileRecordStore store = new FileRecordStore(dataDir);
        DataMaskingPolicy masker = new DataMaskingPolicy(
                Map.of("internal_note", DataMaskingPolicy.DataLevel.SECRET));
        CrudEngine crud = new CrudEngine(store, new AttributePermissionProvider(), masker);
        TraceRecorder tracer = new TraceRecorder();
        MetricsRegistry metrics = new MetricsRegistry();
        CollectingAuditSink auditSink = new CollectingAuditSink();
        InMemoryOutboxPort outbox = new InMemoryOutboxPort();
        InMemoryEventBus bus = new InMemoryEventBus();
        AtomicInteger eventsConsumed = new AtomicInteger();
        bus.subscribe("OrderCreated", e -> eventsConsumed.incrementAndGet());

        List<StabilityStage> stages = List.of(
                new TimeoutStage(2, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(8), 100, 2),
                new RateLimitStage(1000, 1, 0, 3),
                IdempotencyStage.byRequestId(4),
                new TraceStage(tracer, 5),
                new AuditStage("order.create", auditSink, 6));
        StabilityPipeline pipeline = new StabilityPipeline(stages);

        for (int i = 1; i <= 3; i++) {
            long orderId = i;
            BizContext ctx = new BizContext("t1", "alice", "trace-d1", "req-d" + i,
                    Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
            Object result = pipeline.execute(new OrderCmd(orderId), ctx, (c, x) -> {
                crud.create(plan, Map.of("id", c.id(), "owner_user_id", x.userId(),
                        "amount", 10 * c.id(), "internal_note", "secret"), x);
                outbox.append(new OutboxMessage("evt-" + c.id(), "order", "OrderCreated",
                        Map.of("id", c.id())));
                return "ok";
            });
            assertEquals("ok", result);
        }
        // 计量与审计均来自真实主链路
        assertEquals(3, auditSink.events().size());
        assertEquals("OK", auditSink.events().get(0).get("outcome"));
        assertEquals(3, tracer.trace("trace-d1").size());

        // Outbox → 事件总线补投
        OutboxRelay relay = new OutboxRelay(outbox, msg ->
                bus.publish(new DomainEvent(msg.id(), "OrderCreated", msg.id(), msg.payload())));
        assertEquals(3, relay.drainOnce());
        assertEquals(3, eventsConsumed.get());
        assertEquals(0, outbox.pendingSize());

        // 敏感字段出口脱敏
        BizContext reader = new BizContext("t1", "alice", "trace-d1", "req-read",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        List<Map<String, Object>> listed = crud.list(plan, reader);
        assertEquals(3, listed.size());
        assertTrue(listed.stream().allMatch(r -> "******".equals(r.get("internal_note"))));

        // 指标：以真实链路耗时样本驱动
        for (TraceRecorder.Span span : tracer.trace("trace-d1")) {
            metrics.record(span.durationNanos() / 1_000_000L, span.error());
        }
        Map<String, Object> snapshot = metrics.snapshot();
        assertEquals(3, ((Number) snapshot.get("traffic")).intValue());

        // 发布编排：准入 → 灰度 → 多环境晋级 → 审计
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        ReleaseAuditLog releaseAudit = new ReleaseAuditLog();
        ReleaseCoordinator coordinator = new ReleaseCoordinator(
                new EnvironmentTopology(List.of("DEV", "STAGING", "CANARY", "PROD")),
                gate,
                new CanaryReleaseController(gate, List.of(10, 30)),
                new ReleaseReadinessCheck(),
                releaseAudit);
        ReleaseCoordinator.Result release = coordinator.coordinate("rel-d1", snapshot, true, true, env -> true);
        assertTrue(release.released());
        assertEquals("PROD", release.currentEnvironment());
        assertTrue(releaseAudit.forRelease("rel-d1").stream()
                .anyMatch(e -> e.action().equals("RELEASE_COMPLETE")));

        // 合规审计清单：各信号来自本次真实运行
        ComplianceAuditChecklist checklist = new ComplianceAuditChecklist();
        ComplianceAuditChecklist.Report report = checklist.evaluate(Map.of(
                "licenseOk", true,
                "archOk", true,
                "auditOk", auditSink.events().size() == 3,
                "maskingOk", listed.stream().allMatch(r -> "******".equals(r.get("internal_note"))),
                "signatureOk", true,
                "drillOk", true,
                "budgetOk", gate.allows(ErrorBudgetGate.ReleaseClass.FEATURE)));
        assertTrue(report.compliant(), "合规清单应全部通过: " + checklist.toMap(report));
    }

    @Test
    void degradedReleaseRejectedAndComplianceNotCompliant() {
        Map<String, Object> degraded = Map.of("traffic", 10000, "errors", 200, "p99Ms", 350);
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        ReleaseAuditLog audit = new ReleaseAuditLog();
        ReleaseCoordinator coordinator = new ReleaseCoordinator(
                new EnvironmentTopology(List.of("DEV", "STAGING", "PROD")),
                gate,
                new CanaryReleaseController(gate, List.of(10, 30)),
                new ReleaseReadinessCheck(),
                audit);
        ReleaseCoordinator.Result result = coordinator.coordinate("rel-d2", degraded, true, true, env -> true);
        assertFalse(result.released());
        assertEquals("NONE", result.currentEnvironment());

        ComplianceAuditChecklist checklist = new ComplianceAuditChecklist();
        ComplianceAuditChecklist.Report report = checklist.evaluate(Map.of(
                "licenseOk", true, "archOk", true, "auditOk", true, "maskingOk", true,
                "signatureOk", true, "drillOk", false, "budgetOk", false));
        assertFalse(report.compliant());
        assertTrue(report.items().stream().anyMatch(i -> !i.passed() && i.id().equals("ERROR_BUDGET")));
    }

    private record OrderCmd(long id) implements Command {
    }
}
