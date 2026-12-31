package io.github.xiaoyi0424.hyperflow.adapters;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.finops.ResourceQuotaManager;
import io.github.xiaoyi0424.hyperflow.adapters.finops.UsageMeter;
import io.github.xiaoyi0424.hyperflow.adapters.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.adapters.http.CrudHttpAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.adapters.release.EnvironmentTopology;
import io.github.xiaoyi0424.hyperflow.adapters.release.ReleaseAuditLog;
import io.github.xiaoyi0424.hyperflow.adapters.release.ReleaseCoordinator;
import io.github.xiaoyi0424.hyperflow.adapters.security.AccessDecisionEngine;
import io.github.xiaoyi0424.hyperflow.adapters.slo.CanaryReleaseController;
import io.github.xiaoyi0424.hyperflow.adapters.slo.ErrorBudgetGate;
import io.github.xiaoyi0424.hyperflow.adapters.slo.ReleaseReadinessCheck;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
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
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.trace.TraceStage;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 A 验收：阶段 8~15 治理内核接入主运行时后的端到端行为。 */
class StageAGovernanceWiringTest {

    private static ExecutionPlan plan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
    }

    @Test
    void fieldMaskerIsWiredIntoCrudEngineProjection() {
        ExecutionPlan plan = plan();
        DataMaskingPolicy masker = new DataMaskingPolicy(
                Map.of("internal_note", DataMaskingPolicy.DataLevel.SECRET));
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider(), masker);
        BizContext ctx = new BizContext("t1", "alice", "", "r1",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        Map<String, Object> created = engine.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice", "amount", 10, "internal_note", "sensitive"), ctx);
        assertEquals("******", created.get("internal_note"), "SECRET 字段出口统一脱敏");
        assertEquals("******", engine.list(plan, ctx).get(0).get("internal_note"));
    }

    @Test
    void traceStageRecordsSpansInPipeline() {
        TraceRecorder recorder = new TraceRecorder();
        StabilityPipeline pipeline = new StabilityPipeline(List.of(new TraceStage(recorder, 1)));
        BizContext ctx = BizContext.of("t1", "alice", "trace-1", "r1");
        assertEquals("ok", pipeline.execute(new Cmd(), ctx, (c, x) -> "ok"));
        assertThrows(RuntimeException.class,
                () -> pipeline.execute(new Cmd(), ctx, (c, x) -> { throw new RuntimeException("boom"); }));

        assertEquals(2, recorder.spanCount());
        List<TraceRecorder.Span> spans = recorder.trace("trace-1");
        assertEquals(2, spans.size());
        assertEquals(1, spans.stream().filter(TraceRecorder.Span::error).count(), "错误调用标记 error");
    }

    @Test
    void httpAdapterEnforcesAccessControlByDefaultDeny() throws Exception {
        ExecutionPlan plan = plan();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        AccessDecisionEngine access = new AccessDecisionEngine();
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, List.of())
                .withAccessControl(access);
        adapter.register(plan);
        HttpServer server = adapter.start(0);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();
            // 无策略 → 默认拒绝
            HttpResponse<String> denied = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, denied.statusCode(), "无策略时默认拒绝（fail-closed）");

            access.allow("buyer", "t_order", "GET", "prod");
            HttpResponse<String> allowed = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice").header("X-Roles", "buyer")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, allowed.statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpAdapterQuotaMetricsAndTracingHooked() throws Exception {
        ExecutionPlan plan = plan();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        MetricsRegistry metrics = new MetricsRegistry();
        TraceRecorder tracer = new TraceRecorder();
        ResourceQuotaManager quota = new ResourceQuotaManager();
        quota.register(new ResourceQuotaManager.Quota("t1", 1, 1024, 100_000));
        UsageMeter meter = new UsageMeter();
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, List.of())
                .withMetrics(metrics).withTracer(tracer).withQuota(quota, meter);
        adapter.register(plan);
        HttpServer server = adapter.start(0);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> first = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .header("X-Trace-Id", "trace-http-1")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, first.statusCode(), "first body: " + first.body());

            HttpResponse<String> second = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(429, second.statusCode(), "超出配额 fail-closed 拦截");

            HttpResponse<String> prom = client.send(HttpRequest.newBuilder(URI.create(base + "/metrics"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, prom.statusCode());
            assertTrue(prom.body().contains("hyperflow_traffic"), "指标文本端点可用");

            assertTrue(tracer.trace("trace-http-1").size() >= 1, "HTTP 请求记录追踪 span");
            assertTrue(((Number) metrics.snapshot().get("traffic")).intValue() >= 2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void releaseCoordinatorPromotesAllEnvironmentsAndAudits() {
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        ReleaseAuditLog audit = new ReleaseAuditLog();
        ReleaseCoordinator coordinator = new ReleaseCoordinator(
                new EnvironmentTopology(List.of("DEV", "STAGING", "CANARY", "PROD")),
                gate,
                new CanaryReleaseController(gate, List.of(10, 30)),
                new ReleaseReadinessCheck(),
                audit);
        Map<String, Object> healthy = Map.of("traffic", 10000, "errors", 0, "p99Ms", 60);
        ReleaseCoordinator.Result result = coordinator.coordinate("rel-1", healthy, true, true, env -> true);
        assertTrue(result.released());
        assertEquals("PROD", result.currentEnvironment());
        assertEquals(CanaryReleaseController.Phase.STABLE, result.canaryPhase());
        assertTrue(audit.forRelease("rel-1").stream().anyMatch(e -> e.action().equals("RELEASE_COMPLETE")));
    }

    @Test
    void releaseCoordinatorRollsBackWhenBudgetExhaustedAtCanary() {
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 100, 10000);
        ReleaseAuditLog audit = new ReleaseAuditLog();
        ReleaseCoordinator coordinator = new ReleaseCoordinator(
                new EnvironmentTopology(List.of("DEV", "STAGING", "PROD")),
                gate,
                new CanaryReleaseController(gate, List.of(10, 30)),
                new ReleaseReadinessCheck(),
                audit);
        // 准入检查按 P99<=200 通过，但门禁 P99 目标 100 → 灰度启动即回滚
        Map<String, Object> metrics = Map.of("traffic", 10000, "errors", 0, "p99Ms", 150);
        ReleaseCoordinator.Result result = coordinator.coordinate("rel-2", metrics, true, true, env -> true);
        assertFalse(result.released());
        assertEquals(CanaryReleaseController.Phase.ROLLED_BACK, result.canaryPhase());
        assertTrue(audit.forRelease("rel-2").stream().anyMatch(e -> e.action().equals("ROLLBACK")));
    }

    @Test
    void releaseCoordinatorRejectsWhenReadinessFailsAndBlocksAtEnvGate() {
        ReleaseAuditLog audit = new ReleaseAuditLog();
        ReleaseCoordinator coordinator = new ReleaseCoordinator(
                new EnvironmentTopology(List.of("DEV", "STAGING", "PROD")),
                new ErrorBudgetGate(0.9999, 200, 10000),
                new CanaryReleaseController(new ErrorBudgetGate(0.9999, 200, 10000), List.of(10, 30)),
                new ReleaseReadinessCheck(),
                audit);
        Map<String, Object> degraded = Map.of("traffic", 10000, "errors", 100, "p99Ms", 60);
        ReleaseCoordinator.Result rejected = coordinator.coordinate("rel-3", degraded, true, true, env -> true);
        assertFalse(rejected.released());
        assertEquals("NONE", rejected.currentEnvironment());

        Map<String, Object> healthy = Map.of("traffic", 10000, "errors", 0, "p99Ms", 60);
        ReleaseCoordinator.Result blocked = coordinator.coordinate("rel-4", healthy, true, true,
                env -> !"STAGING".equals(env));
        assertFalse(blocked.released());
        assertEquals("DEV", blocked.currentEnvironment());
        assertTrue(audit.forRelease("rel-4").stream().anyMatch(e -> e.action().equals("PROMOTE_BLOCKED")));
    }

    private record Cmd() implements Command {
    }
}
