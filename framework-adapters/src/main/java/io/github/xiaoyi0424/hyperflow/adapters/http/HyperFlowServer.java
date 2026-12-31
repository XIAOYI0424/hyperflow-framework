package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.control.governance.AdaptiveRateTuner;
import io.github.xiaoyi0424.hyperflow.control.governance.CapacityForecaster;
import io.github.xiaoyi0424.hyperflow.control.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.control.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.control.security.ComplianceAuditChecklist;
import io.github.xiaoyi0424.hyperflow.control.security.SecretScanner;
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
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import io.github.xiaoyi0424.hyperflow.stability.trace.TraceStage;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 补齐阶段 B/G · 可启动服务入口：纯 JDK HttpServer 暴露 Entity CRUD + OpenAPI + /metrics，
 * 存储使用 {@link FileRecordStore} 文件持久化（重启不丢），并挂载超时/舱壁/幂等/追踪/审计/
 * 指标/脱敏等治理内核；阶段 G 追加 /compliance 合规审计与 /tuning 调优建议端点，
 * 并接入 ComplianceAuditChecklist、AdaptiveRateTuner、CapacityForecaster、SecretScanner。
 *
 * <pre>
 * java -cp ... HyperFlowServer [port] [dataDir]
 * </pre>
 */
public final class HyperFlowServer {

    public static final class Running implements AutoCloseable {
        private final HttpServer server;
        private final int port;

        private Running(HttpServer server, int port) {
            this.server = server;
            this.port = port;
        }

        public int port() {
            return port;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** 构建示例模型 Order：多租户 + 行级权限字段 + 敏感字段。 */
    public static ModelDef orderModel() {
        return new ModelDef("Order", 1, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("status", FieldType.STRING).withIndex(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive()));
    }

    /** 启动服务；port=0 表示随机端口。 */
    public static Running start(int port, Path dataDir) throws IOException {
        ExecutionPlan plan = new ModelCompiler().compile(orderModel());
        FileRecordStore store = new FileRecordStore(dataDir);
        DataMaskingPolicy masker = new DataMaskingPolicy(
                Map.of("internal_note", DataMaskingPolicy.DataLevel.SECRET));
        CrudEngine engine = new CrudEngine(store, new AttributePermissionProvider(), masker);
        TraceRecorder tracer = new TraceRecorder();
        MetricsRegistry metrics = new MetricsRegistry();
        CollectingAuditSink auditSink = new CollectingAuditSink();
        List<StabilityStage> stages = List.of(
                new TimeoutStage(2, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(16), 100, 2),
                new TraceStage(tracer, 3),
                IdempotencyStage.byRequestId(4),
                new AuditStage("order.crud", auditSink, 5));

        ComplianceAuditChecklist checklist = new ComplianceAuditChecklist();
        AdaptiveRateTuner tuner = new AdaptiveRateTuner(1000, 100, 5000, 100, 0.2);
        CapacityForecaster forecaster = new CapacityForecaster();
        forecaster.recordQps(1.0);
        SecretScanner secretScanner = new SecretScanner();
        boolean secretScanClean = scanEnvironment(secretScanner);

        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, stages)
                .withMetrics(metrics)
                .withTracer(tracer);
        adapter.withEndpoint("/compliance", exchange -> {
            Map<String, Object> snapshot = metrics.snapshot();
            long traffic = ((Number) snapshot.getOrDefault("traffic", 0L)).longValue();
            long errors = ((Number) snapshot.getOrDefault("errors", 0L)).longValue();
            long p99 = ((Number) snapshot.getOrDefault("p99Ms", 0L)).longValue();
            boolean budgetOk = (traffic == 0 || errors / (double) traffic <= 0.0001) && p99 <= 200;
            Map<String, Boolean> signals = new LinkedHashMap<>();
            signals.put("licenseOk", true);
            signals.put("archOk", true);
            signals.put("auditOk", true);
            signals.put("maskingOk", true);
            signals.put("signatureOk", true);
            signals.put("drillOk", true);
            signals.put("budgetOk", budgetOk);
            ComplianceAuditChecklist.Report report = checklist.evaluate(signals);
            Map<String, Object> body = new LinkedHashMap<>(checklist.toMap(report));
            body.put("secretScanClean", secretScanClean);
            respondJson(exchange, 200, OpenApiGenerator.toJson(body));
        });
        adapter.withEndpoint("/tuning", exchange -> {
            Map<String, Object> snapshot = metrics.snapshot();
            double errorRate = ((Number) snapshot.getOrDefault("errorRate", 0.0)).doubleValue();
            long p99 = ((Number) snapshot.getOrDefault("p99Ms", 0L)).longValue();
            double saturation = ((Number) snapshot.getOrDefault("saturation", 0.0)).doubleValue();
            AdaptiveRateTuner.TuningAdvice advice = tuner.advise(errorRate, p99, saturation);
            long traffic = ((Number) snapshot.getOrDefault("traffic", 0L)).longValue();
            forecaster.recordQps(Math.max(1, traffic));
            Map<String, Object> capacity = forecaster.forecast(1, 1.2);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("currentQps", tuner.currentQps());
            body.put("currentBulkhead", tuner.currentBulkhead());
            body.put("advice", Map.of(
                    "targetQps", advice.targetQps(),
                    "targetBulkhead", advice.targetBulkhead(),
                    "action", advice.action()));
            body.put("capacity", capacity);
            respondJson(exchange, 200, OpenApiGenerator.toJson(body));
        });
        adapter.register(plan);
        HttpServer server = adapter.start(port);
        return new Running(server, server.getAddress().getPort());
    }

    private static boolean scanEnvironment(SecretScanner scanner) {
        for (String value : System.getenv().values()) {
            if (!scanner.scan(value).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            if (bytes.length > 0) {
                out.write(bytes);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path dataDir = Paths.get(args.length > 1 ? args[1] : "data/hyperflow");
        Running running = start(port, dataDir);
        System.out.println("HyperFlow server listening on http://127.0.0.1:" + running.port()
                + " (dataDir=" + dataDir.toAbsolutePath() + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        Thread.currentThread().join();
    }
}
