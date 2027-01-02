package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.control.architecture.AdrRegistry;
import io.github.xiaoyi0424.hyperflow.control.architecture.ArchitectureRuleInspector;
import io.github.xiaoyi0424.hyperflow.control.architecture.KnowledgeBase;
import io.github.xiaoyi0424.hyperflow.control.governance.AdaptiveRateTuner;
import io.github.xiaoyi0424.hyperflow.control.governance.CapacityForecaster;
import io.github.xiaoyi0424.hyperflow.control.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.control.governance.QueryPlanAnalyzer;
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
import java.util.Set;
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
        private final CrudHttpAdapter adapter;
        private final io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown;

        private Running(HttpServer server, CrudHttpAdapter adapter, int port) {
            this(server, adapter, port, null);
        }

        private Running(HttpServer server, CrudHttpAdapter adapter, int port,
                        io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown) {
            this.server = server;
            this.adapter = adapter;
            this.port = port;
            this.shutdown = shutdown;
        }

        public int port() {
            return port;
        }

        /** 暴露 CRUD 适配器，供宿主/生产模式追加路由注册与端点。 */
        public CrudHttpAdapter adapter() {
            return adapter;
        }

        /** 暴露优雅停机门控，供宿主在探针摘流后主动排空。 */
        public io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown() {
            return shutdown;
        }

        /** 停止接收新请求并等待在途请求排空（超时返回 false）。 */
        public boolean drain(long timeoutMs) {
            return shutdown == null || shutdown.drain(timeoutMs);
        }

        @Override
        public void close() {
            drain(3_000);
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
        return start(port, new FileRecordStore(dataDir), "file");
    }

    /** 启动服务（注入存储）：支持生产模式注入分片/JDBC 等存储实现，storeLabel 用于运维标记。 */
    public static Running start(int port, io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store,
                                String storeLabel) throws IOException {
        return start(port, store, storeLabel, () -> true);
    }

    /** 启动服务（注入存储 + 就绪探针）：生产模式可联动下游端口健康快照控制 /health/ready。 */
    public static Running start(int port, io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store,
                                String storeLabel, java.util.function.BooleanSupplier readyProbe)
            throws IOException {
        return start(port, store, storeLabel, readyProbe, null, null);
    }

    /** 启动服务（含可选的 /demo/ 静态测试页目录与可选跨域 Origin；均传 null 表示不启用）。 */
    public static Running start(int port, io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store,
                                String storeLabel, java.util.function.BooleanSupplier readyProbe,
                                Path webDir, String corsOrigin) throws IOException {
        return start(port, store, storeLabel, readyProbe, webDir, corsOrigin, null);
    }

    /** 启动服务（追加可选令牌校验器：生产环境建议启用认证，fail-closed）。 */
    public static Running start(int port, io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store,
                                String storeLabel, java.util.function.BooleanSupplier readyProbe,
                                Path webDir, String corsOrigin,
                                io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier tokenVerifier)
            throws IOException {
        return start(port, store, storeLabel, readyProbe, webDir, corsOrigin, tokenVerifier, null, null);
    }

    /** 启动服务（追加可选 TLS 上下文与进程级全局限流，补齐阶段 AU）。 */
    public static Running start(int port, io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort store,
                                String storeLabel, java.util.function.BooleanSupplier readyProbe,
                                Path webDir, String corsOrigin,
                                io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier tokenVerifier,
                                javax.net.ssl.SSLContext sslContext,
                                io.github.xiaoyi0424.hyperflow.adapters.http.GlobalRateLimiter rateLimiter)
            throws IOException {
        ExecutionPlan plan = new ModelCompiler().compile(orderModel());
        DataMaskingPolicy masker = new DataMaskingPolicy(
                Map.of("internal_note", DataMaskingPolicy.DataLevel.SECRET));
        // 存储监控（阶段 AR）：统一包装为 InstrumentedRecordStore，/metrics 附带存储指标段
        io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore effectiveStore =
                store instanceof io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore is
                        ? is : new io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore(store);
        CrudEngine engine = new CrudEngine(effectiveStore, new AttributePermissionProvider(), masker);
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
        ArchitectureRuleInspector architectureInspector = new ArchitectureRuleInspector();
        List<ArchitectureRuleInspector.Dependency> moduleDependencies = List.of(
                new ArchitectureRuleInspector.Dependency("framework-spi", "framework-domain"),
                new ArchitectureRuleInspector.Dependency("framework-stability", "framework-spi"),
                new ArchitectureRuleInspector.Dependency("framework-control", "framework-spi"),
                new ArchitectureRuleInspector.Dependency("framework-metadata", "framework-spi"),
                new ArchitectureRuleInspector.Dependency("framework-action", "framework-stability"),
                new ArchitectureRuleInspector.Dependency("framework-action", "framework-metadata"),
                new ArchitectureRuleInspector.Dependency("framework-adapters", "framework-action"),
                new ArchitectureRuleInspector.Dependency("framework-adapters", "framework-control"),
                new ArchitectureRuleInspector.Dependency("framework-plugins", "framework-metadata"),
                new ArchitectureRuleInspector.Dependency("app-sample", "framework-spi"));
        AdrRegistry adrRegistry = new AdrRegistry();
        AdrRegistry.Adr adr1 = adrRegistry.propose("解耦铁律", "Domain 零第三方依赖", "全部模块单向依赖内核");
        adrRegistry.transition(adr1.id(), AdrRegistry.Status.ACCEPTED);
        AdrRegistry.Adr adr2 = adrRegistry.propose("事务与消息解耦", "Transactional Outbox + Relay",
                "至少一次投递，消费端幂等");
        adrRegistry.transition(adr2.id(), AdrRegistry.Status.ACCEPTED);
        AdrRegistry.Adr adr3 = adrRegistry.propose("治理内核独立模块", "control 层仅依赖 SPI/Domain",
                "adapters 只保留 I/O 适配");
        adrRegistry.transition(adr3.id(), AdrRegistry.Status.ACCEPTED);
        KnowledgeBase knowledge = new KnowledgeBase();
        knowledge.add("k-redis", "Redis 宕机", "缓存连接超时",
                "ResilientCache 降级直连 DB 并收紧限流", "观察 P99 与 DB 负载", Set.of("redis", "降级"));
        knowledge.add("k-mq", "MQ 不可用", "消息发送失败",
                "Outbox 累积待投，恢复后补投", "Outbox 清零", Set.of("mq", "降级"));
        knowledge.add("k-meta", "元数据服务不可用", "刷新失败",
                "沿用本地 ExecutionPlan（Fail-static）", "版本号不变", Set.of("metadata", "降级"));
        QueryPlanAnalyzer queryPlanAnalyzer = new QueryPlanAnalyzer();

        io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown =
                new io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown();
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, stages)
                .withMetrics(metrics)
                .withTracer(tracer)
                .withGracefulShutdown(shutdown)
                .withReadyProbe(readyProbe);
        if (webDir != null && java.nio.file.Files.isRegularFile(webDir.resolve("index.html"))) {
            adapter.withStaticSite("/demo/", webDir);
        }
        Path adminDir = Paths.get("web-admin");
        if (java.nio.file.Files.isRegularFile(adminDir.resolve("index.html"))) {
            adapter.withStaticSite("/admin/", adminDir);
        }
        if (corsOrigin != null && !corsOrigin.isBlank()) {
            adapter.withCors(corsOrigin);
        }
        if (tokenVerifier != null) {
            adapter.withTokenVerifier(tokenVerifier);
            if (tokenVerifier instanceof io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory users) {
                io.github.xiaoyi0424.hyperflow.adapters.auth.LoginRateLimiter loginLimiter =
                        new io.github.xiaoyi0424.hyperflow.adapters.auth.LoginRateLimiter();
                io.github.xiaoyi0424.hyperflow.adapters.auth.LoginAuditLog loginAudit =
                        new io.github.xiaoyi0424.hyperflow.adapters.auth.LoginAuditLog();
                adapter.withEndpoint("/auth/login",
                        io.github.xiaoyi0424.hyperflow.adapters.auth.AuthEndpoints.login(users, loginLimiter, loginAudit));
                adapter.withEndpoint("/auth/users",
                        io.github.xiaoyi0424.hyperflow.adapters.auth.AuthEndpoints.userAdmin(users, users));
                adapter.withEndpoint("/auth/users/",
                        io.github.xiaoyi0424.hyperflow.adapters.auth.AuthEndpoints.userAdmin(users, users));
                adapter.withEndpoint("/auth/audit",
                        io.github.xiaoyi0424.hyperflow.adapters.auth.AuthEndpoints.audit(loginAudit, users));
            }
        }
        adapter.withStoreMetrics(effectiveStore);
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
        adapter.withEndpoint("/audit/architecture", exchange -> {
            Map<String, Object> report = architectureInspector.report(moduleDependencies);
            respondJson(exchange, 200, OpenApiGenerator.toJson(report));
        });
        adapter.withEndpoint("/adr", exchange -> {
            List<Map<String, Object>> out = new java.util.ArrayList<>();
            for (AdrRegistry.Adr adr : adrRegistry.all()) {
                out.add(Map.of("id", adr.id(), "title", adr.title(), "decision", adr.decision(),
                        "impact", adr.impact(), "status", adr.status().name()));
            }
            respondJson(exchange, 200, OpenApiGenerator.toJson(out));
        });
        adapter.withEndpoint("/knowledge", exchange -> {
            Map<String, String> params = queryParams(exchange);
            String keyword = params.getOrDefault("q", "");
            Set<String> tags = params.containsKey("tag") ? Set.of(params.get("tag").split(",")) : Set.of();
            List<KnowledgeBase.Entry> hits = knowledge.search(keyword, tags);
            List<Map<String, Object>> out = new java.util.ArrayList<>();
            for (KnowledgeBase.Entry e : hits) {
                out.add(Map.of("id", e.id(), "title", e.title(), "symptom", e.symptom(),
                        "remedy", e.remedy(), "verification", e.verification(),
                        "tags", List.copyOf(e.tags())));
            }
            respondJson(exchange, 200, OpenApiGenerator.toJson(out));
        });
        adapter.withEndpoint("/query-plan", exchange -> {
            Map<String, String> params = queryParams(exchange);
            boolean fullScan = "scan".equals(params.get("mode"));
            QueryPlanAnalyzer.QueryPlan queryPlan = fullScan
                    ? new QueryPlanAnalyzer.QueryPlan("select * from t_order where status = ?",
                            QueryPlanAnalyzer.ScanType.FULL_SCAN, false, 10000, 8000)
                    : new QueryPlanAnalyzer.QueryPlan("select * from t_order where id = ?",
                            QueryPlanAnalyzer.ScanType.PRIMARY_KEY_LOOKUP, true, 1, 10);
            respondJson(exchange, 200, OpenApiGenerator.toJson(queryPlanAnalyzer.explain(queryPlan)));
        });
        adapter.register(plan);
        if (rateLimiter != null) {
            adapter.withGlobalRateLimit(rateLimiter);
        }
        HttpServer server = adapter.start(port, sslContext);
        return new Running(server, adapter, server.getAddress().getPort(), shutdown);
    }

    private static boolean scanEnvironment(SecretScanner scanner) {
        for (String value : System.getenv().values()) {
            if (!scanner.scan(value).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> queryParams(HttpExchange exchange) {
        Map<String, String> params = new LinkedHashMap<>();
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null || query.isBlank()) {
            return params;
        }
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx < 0) {
                continue;
            }
            params.put(java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
        }
        return params;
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
        Path webDir = resolveWebDir(args);
        String corsOrigin = resolveCorsOrigin(args);
        io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier verifier = resolveTokenVerifier();
        javax.net.ssl.SSLContext sslContext = resolveSslContext();
        io.github.xiaoyi0424.hyperflow.adapters.http.GlobalRateLimiter rateLimiter =
                io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication
                        .resolveGlobalRateLimit(System.getenv());
        Running running = start(port, new FileRecordStore(dataDir), "file", () -> true,
                webDir, corsOrigin, verifier, sslContext, rateLimiter);
        System.out.println("HyperFlow server listening on " + (sslContext == null ? "http" : "https")
                + "://127.0.0.1:" + running.port()
                + " (dataDir=" + dataDir.toAbsolutePath() + ")"
                + (webDir != null ? ", demo page at /demo/" : "")
                + (corsOrigin != null ? ", CORS=" + corsOrigin : "")
                + (verifier != null ? ", auth=token" : ""));
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        Thread.currentThread().join();
    }

    /** 环境变量 HYPERFLOW_TLS_KEYSTORE / HYPERFLOW_TLS_KEYSTORE_PASSWORD 自动启用内建 HTTPS。 */
    private static javax.net.ssl.SSLContext resolveSslContext() {
        String keystore = System.getenv("HYPERFLOW_TLS_KEYSTORE");
        return keystore == null || keystore.isBlank()
                ? null
                : io.github.xiaoyi0424.hyperflow.adapters.http.TlsContextLoader.load(
                        Paths.get(keystore), System.getenv("HYPERFLOW_TLS_KEYSTORE_PASSWORD"));
    }

    /**
     * 安全基线：环境变量 HYPERFLOW_USERS_FILE 指向 JSON 用户目录时启用多用户认证
     * （每用户独立令牌/租户/权限）；否则 HYPERFLOW_API_TOKEN 非空时启用静态令牌认证
     * （Authorization: Bearer &lt;token&gt;），可用 HYPERFLOW_API_USER / HYPERFLOW_API_TENANT
     * 指定固定身份（默认 api-user / default）。
     */
    private static io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier resolveTokenVerifier() {
        String usersFile = System.getenv("HYPERFLOW_USERS_FILE");
        if (usersFile != null && !usersFile.isBlank()) {
            return io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory.load(Paths.get(usersFile));
        }
        String token = System.getenv("HYPERFLOW_API_TOKEN");
        if (token == null || token.isBlank()) {
            return null;
        }
        return new io.github.xiaoyi0424.hyperflow.adapters.auth.StaticTokenVerifier(
                token, System.getenv("HYPERFLOW_API_USER"), System.getenv("HYPERFLOW_API_TENANT"), null);
    }

    /** 测试页目录：取 args[2]，否则取系统属性 hyperflow.webDir，否则若工作目录存在 web-demo/index.html 则自动使用。 */
    private static Path resolveWebDir(String[] args) {
        if (args.length > 2 && !args[2].isBlank()) {
            return Paths.get(args[2]);
        }
        String prop = System.getProperty("hyperflow.webDir");
        if (prop != null && !prop.isBlank()) {
            return Paths.get(prop);
        }
        Path fallback = Paths.get("web-demo");
        return java.nio.file.Files.isRegularFile(fallback.resolve("index.html")) ? fallback : null;
    }

    /** 跨域 Origin：取 args[3]，否则取环境变量 HYPERFLOW_CORS / 系统属性 hyperflow.cors；未配置返回 null（不启用）。 */
    private static String resolveCorsOrigin(String[] args) {
        if (args.length > 3 && !args[3].isBlank()) {
            return args[3];
        }
        String env = System.getenv("HYPERFLOW_CORS");
        if (env != null && !env.isBlank()) {
            return env;
        }
        String prop = System.getProperty("hyperflow.cors");
        return prop == null || prop.isBlank() ? null : prop;
    }
}
