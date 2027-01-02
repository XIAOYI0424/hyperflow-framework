package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.control.finops.ResourceQuotaManager;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.control.finops.UsageMeter;
import io.github.xiaoyi0424.hyperflow.control.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.observability.PrometheusTextExporter;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.control.security.AccessDecisionEngine;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 自动 CRUD HTTP 适配器（基于 JDK 内置 HttpServer，零第三方依赖）。
 * 声明一个 Model 即自动暴露 REST CRUD + OpenAPI + Prometheus 指标，无需手写 Controller。
 * 所有请求经 StabilityPipeline（含 P0 超时/舱壁/追踪）执行；
 * 可选挂载访问决策（默认拒绝）、租户用量配额（fail-closed）与黄金四指标/链路追踪。
 */
public final class CrudHttpAdapter {
    private final ExecutionPlanStore planStore;
    private final CrudEngine crudEngine;
    private final StabilityPipeline pipeline;
    private final List<ExecutionPlan> registeredPlans = new java.util.concurrent.CopyOnWriteArrayList<>();

    private MetricsRegistry metrics;
    private TraceRecorder tracer;
    private AccessDecisionEngine accessControl;
    private ResourceQuotaManager quotaManager;
    private UsageMeter usageMeter;
    private io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier tokenVerifier;
    private io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown;
    private io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore storeMetrics;
    private GlobalRateLimiter rateLimiter;
    private java.util.function.BooleanSupplier readyProbe;
    private String corsOrigin;
    private final Map<String, HttpHandler> extraEndpoints = new java.util.LinkedHashMap<>();
    private final Map<String, java.nio.file.Path> staticSites = new java.util.LinkedHashMap<>();

    public CrudHttpAdapter(ExecutionPlanStore planStore, CrudEngine crudEngine,
                           List<StabilityStage> stages) {
        this.planStore = planStore;
        this.crudEngine = crudEngine;
        this.pipeline = new StabilityPipeline(stages);
    }

    /** 挂载黄金四指标（同时暴露 /metrics 文本端点）。 */
    public CrudHttpAdapter withMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
        return this;
    }

    /** 挂载链路追踪：每个 HTTP 请求记录一个 span。 */
    public CrudHttpAdapter withTracer(TraceRecorder tracer) {
        this.tracer = tracer;
        return this;
    }

    /** 挂载访问决策引擎：未配置策略时按默认拒绝（fail-closed）。 */
    public CrudHttpAdapter withAccessControl(AccessDecisionEngine accessControl) {
        this.accessControl = accessControl;
        return this;
    }

    /** 挂载租户资源配额：超额即 429 QUOTA_EXCEEDED。 */
    public CrudHttpAdapter withQuota(ResourceQuotaManager quotaManager, UsageMeter usageMeter) {
        this.quotaManager = quotaManager;
        this.usageMeter = usageMeter;
        return this;
    }

    /** 注册额外治理/运维端点（如 /compliance、/tuning），随服务启动暴露。 */
    public CrudHttpAdapter withEndpoint(String path, HttpHandler handler) {
        extraEndpoints.put(path, handler);
        return this;
    }

    /** 挂载 JWT 令牌校验器（Bearer token）：配置后无有效 token 即 401。 */
    public CrudHttpAdapter withTokenVerifier(io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier verifier) {
        this.tokenVerifier = verifier;
        return this;
    }

    /** 挂载优雅停机门控：drain 期间拒绝新请求（503）并等待在途请求归零，同时暴露 K8s 探针。 */
    public CrudHttpAdapter withGracefulShutdown(
            io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown) {
        this.shutdown = shutdown;
        return this;
    }

    /** 挂载外部就绪探针（如下游端口健康快照）：返回 false 时 /health/ready 转 503。 */
    public CrudHttpAdapter withReadyProbe(java.util.function.BooleanSupplier readyProbe) {
        this.readyProbe = readyProbe;
        return this;
    }

    /**
     * 挂载静态页面目录（同一 HttpServer 托管测试页/静态资源，无需额外 Web 服务器）。
     * prefix 形如 "/demo/"，请求 /demo/ 或 /demo/index.html 返回该目录下的 index.html；
     * 路径越界（.. 穿越）返回 403。
     */
    public CrudHttpAdapter withStaticSite(String prefix, java.nio.file.Path dir) {
        String normalized = prefix.endsWith("/") ? prefix : prefix + "/";
        staticSites.put(normalized, dir.toAbsolutePath().normalize());
        return this;
    }

    /** 启用跨域（如 "*" 或指定 Origin）：用于测试页异地托管/本地打开时跨源访问全部端点。 */
    public CrudHttpAdapter withCors(String allowedOrigin) {
        this.corsOrigin = allowedOrigin;
        return this;
    }

    /** 挂载存储监控（阶段 AR）：/metrics 端点在黄金四指标后附加「模型×操作」存储指标段。 */
    public CrudHttpAdapter withStoreMetrics(
            io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore instrumented) {
        this.storeMetrics = Objects.requireNonNull(instrumented, "instrumented");
        return this;
    }

    /**
     * 挂载进程级全局限流（补齐阶段 AU）：全部 HTTP 端点（/api、/actions、/auth、
     * 静态页、健康探针除外——探针不过限流以免探活被误杀）共享一个令牌桶，超限 429。
     */
    public CrudHttpAdapter withGlobalRateLimit(GlobalRateLimiter limiter) {
        this.rateLimiter = Objects.requireNonNull(limiter, "limiter");
        return this;
    }

    /** 停止接收新请求并等待在途请求排空；未配置优雅停机时返回 true。 */
    public boolean drain(long timeoutMs) {
        return shutdown == null || shutdown.drain(timeoutMs);
    }

    public HttpServer start(int port) throws IOException {
        return start(port, null);
    }

    /** 启动服务：提供 SSLContext 时使用 {@code HttpsServer} 内建 HTTPS（补齐阶段 AU）。 */
    public HttpServer start(int port, javax.net.ssl.SSLContext sslContext) throws IOException {
        HttpServer server;
        if (sslContext != null) {
            com.sun.net.httpserver.HttpsServer https =
                    com.sun.net.httpserver.HttpsServer.create(new InetSocketAddress(port), 0);
            https.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(sslContext));
            server = https;
        } else {
            server = HttpServer.create(new InetSocketAddress(port), 0);
        }
        server.createContext("/api/", wrap(this::handleApi));
        server.createContext("/openapi.json", wrap(this::handleOpenApi));
        server.createContext("/metrics", wrapExempt(this::handleMetrics));
        server.createContext("/health/live", wrapExempt(exchange -> respond(exchange, 200, "{\"status\":\"UP\"}")));
        server.createContext("/health/ready", wrapExempt(exchange -> {
            boolean accepting = shutdown == null || shutdown.accepting();
            boolean externalReady = readyProbe == null || readyProbe.getAsBoolean();
            boolean ready = accepting && externalReady;
            respond(exchange, ready ? 200 : 503,
                    ready ? "{\"status\":\"READY\"}"
                            : "{\"status\":\"" + (accepting ? "UNHEALTHY" : "DRAINING") + "\"}");
        }));
        for (Map.Entry<String, HttpHandler> entry : extraEndpoints.entrySet()) {
            server.createContext(entry.getKey(), wrap(entry.getValue()));
        }
        for (Map.Entry<String, java.nio.file.Path> entry : staticSites.entrySet()) {
            String prefix = entry.getKey();
            java.nio.file.Path root = entry.getValue();
            server.createContext(prefix, wrap(exchange -> handleStatic(prefix, root, exchange)));
        }
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "hyperflow-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        return server;
    }

    /**
     * 全局包装：全局限流（429）→ CORS 响应头与 OPTIONS 预检（204）→ 业务处理。
     * 探针/指标在 start() 注册时使用 {@link #wrapExempt} 豁免限流（监控探活不被业务洪峰误伤）。
     */
    private HttpHandler wrap(HttpHandler handler) {
        HttpHandler wrapped = handler;
        if (rateLimiter != null) {
            GlobalRateLimiter limiter = rateLimiter;
            HttpHandler base = wrapped;
            wrapped = exchange -> {
                if (!limiter.tryAcquire()) {
                    respond(exchange, 429, "{\"error\":\"RATE_LIMITED\"}");
                    return;
                }
                base.handle(exchange);
            };
        }
        return withCors(wrapped);
    }

    /** 豁免限流的注册包装（探针与指标），CORS 行为不变。 */
    private HttpHandler wrapExempt(HttpHandler handler) {
        return withCors(handler);
    }

    private HttpHandler withCors(HttpHandler handler) {
        if (corsOrigin == null) {
            return handler;
        }
        return exchange -> {
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", corsOrigin);
            exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
            exchange.getResponseHeaders().set("Access-Control-Allow-Headers",
                    "Content-Type, Authorization, X-Tenant-Id, X-User-Id, X-Data-Perm, X-Column-Perm, "
                            + "X-Roles, X-Env, X-Trace-Id, X-Request-Id");
            exchange.getResponseHeaders().set("Vary", "Origin");
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            handler.handle(exchange);
        };
    }

    /** 静态资源处理：GET/HEAD、index.html 默认页、按扩展名 Content-Type、禁止目录穿越。 */
    private void handleStatic(String prefix, java.nio.file.Path root, HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String relative = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
        if (relative.isEmpty() || relative.endsWith("/")) {
            relative = relative + "index.html";
        }
        java.nio.file.Path file = root.resolve(relative).normalize();
        if (!file.startsWith(root)) {
            respond(exchange, 403, "{\"error\":\"FORBIDDEN\"}");
            return;
        }
        if (!java.nio.file.Files.isRegularFile(file)) {
            respond(exchange, 404, "{\"error\":\"NOT_FOUND\"}");
            return;
        }
        byte[] bytes = java.nio.file.Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", staticContentType(file.getFileName().toString()));
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
        if (!"HEAD".equals(method) && bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } else {
            exchange.close();
        }
    }

    private static String staticContentType(String fileName) {
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "text/html; charset=utf-8";
        }
        if (lower.endsWith(".js")) {
            return "text/javascript; charset=utf-8";
        }
        if (lower.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (lower.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".ico")) {
            return "image/x-icon";
        }
        if (lower.endsWith(".txt") || lower.endsWith(".md")) {
            return "text/plain; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private void handleOpenApi(HttpExchange exchange) throws IOException {
        respond(exchange, 200, OpenApiGenerator.toJson(OpenApiGenerator.generate(registeredPlans)));
    }

    private void handleMetrics(HttpExchange exchange) throws IOException {
        String text = metrics == null
                ? "# hyperflow metrics not configured\n"
                : new PrometheusTextExporter().render(metrics.snapshot(), "hyperflow");
        if (storeMetrics != null) {
            text = text + storeMetrics.renderPrometheus("hyperflow");
        }
        if (rateLimiter != null) {
            text = text + "# TYPE hyperflow_rate_limited_total counter\n"
                    + "hyperflow_rate_limited_total " + rateLimiter.rejectedCount() + "\n";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            if (bytes.length > 0) {
                out.write(bytes);
            }
        }
    }

    public void register(ExecutionPlan plan) {
        planStore.put(plan);
        registeredPlans.removeIf(p -> p.modelName().equals(plan.modelName()));
        registeredPlans.add(plan);
    }

    /** 统一入口：优雅停机门控 → 黄金四指标与链路追踪 span → 分发到具体处理。 */
    private void handleApi(HttpExchange exchange) throws IOException {
        if (shutdown != null && !shutdown.tryEnter()) {
            respond(exchange, 503, "{\"error\":\"SHUTTING_DOWN\"}");
            return;
        }
        long startNanos = System.nanoTime();
        boolean[] error = {false};
        try {
            doHandleApi(exchange, error);
        } catch (BizException e) {
            error[0] = true;
            int status = switch (e.errorCode().code()) {
                case "STABILITY.TIMEOUT" -> 504;
                case "STABILITY.BULKHEAD_FULL" -> 429;
                default -> 400;
            };
            respond(exchange, status, "{\"error\":\"" + e.errorCode().code() + "\"}");
        } catch (IllegalArgumentException e) {
            error[0] = true;
            respond(exchange, 400, "{\"error\":" + JsonCodec.write(e.getMessage()) + "}");
        } catch (RuntimeException e) {
            error[0] = true;
            respond(exchange, 500, "{\"error\":\"INTERNAL\",\"detail\":\""
                    + String.valueOf(e.getClass().getSimpleName()) + "\"}");
        } finally {
            if (shutdown != null) {
                shutdown.exit();
            }
            long durationNanos = System.nanoTime() - startNanos;
            if (metrics != null) {
                metrics.record(durationNanos / 1_000_000L, error[0]);
            }
            if (tracer != null) {
                String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
                tracer.record("http:" + exchange.getRequestMethod() + ":"
                                + exchange.getRequestURI().getPath(),
                        traceId == null ? "" : traceId, durationNanos, error[0]);
            }
        }
    }

    private void doHandleApi(HttpExchange exchange, boolean[] error) throws IOException {
        String path = exchange.getRequestURI().getPath(); // /api/t_order 或 /api/t_order/{id}
        String[] parts = path.split("/");
        if (parts.length < 3) {
            error[0] = true;
            respond(exchange, 404, "{\"error\":\"NOT_FOUND\"}");
            return;
        }
        String tableName = parts[2];
        ExecutionPlan plan = findPlanByTable(tableName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown model table: " + tableName));
        String method = exchange.getRequestMethod();

        // 身份来源铁律：启用认证时以令牌解析出的 Identity 为唯一身份来源，
        // 忽略客户端自报的 X-User-Id / X-Tenant-Id / X-Data-Perm / X-Column-Perm / X-Roles / X-Env，
        // 杜绝身份伪造与越权；未启用认证时才回退到宿主网关注入的请求头。
        io.github.xiaoyi0424.hyperflow.spi.auth.Identity verifiedIdentity = null;
        if (tokenVerifier != null) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : auth;
            if (token == null || token.isBlank()) {
                error[0] = true;
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
                return;
            }
            verifiedIdentity = tokenVerifier.verify(token).orElse(null);
            if (verifiedIdentity == null) {
                error[0] = true;
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
                return;
            }
        }
        BizContext ctx = contextOf(exchange, verifiedIdentity);

        // 访问决策（可选）：默认拒绝，策略命中才放行
        if (accessControl != null && !accessControl.decide(
                accessRequest(exchange, ctx, tableName, method, verifiedIdentity))) {
            error[0] = true;
            respond(exchange, 403, "{\"error\":\"FORBIDDEN\"}");
            return;
        }
        // 租户配额（可选）：超额 fail-closed 拦截
        if (quotaManager != null && usageMeter != null) {
            ResourceQuotaManager.Decision decision = quotaManager.check(usageMeter.tenantUsage(ctx.tenantId()));
            if (!decision.allowed()) {
                error[0] = true;
                respond(exchange, 429, "{\"error\":\"QUOTA_EXCEEDED\"}");
                return;
            }
        }
        long handlerStart = System.nanoTime();
        try {
            if (parts.length == 3 && "GET".equals(method)) {
                Object body = pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> crudEngine.list(plan, x));
                respond(exchange, 200, OpenApiGenerator.toJson(body));
            } else if (parts.length == 3 && "POST".equals(method)) {
                String payload = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> parsed = io.github.xiaoyi0424.hyperflow.control.json.JsonCodec.parseObject(payload);
                Object body = pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> crudEngine.create(plan, parsed, x));
                respond(exchange, 201, OpenApiGenerator.toJson(body));
            } else if (parts.length == 4 && "GET".equals(method)) {
                Object body = pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> crudEngine.findById(plan, parts[3], x)
                                .orElseThrow(() -> new IllegalArgumentException("Not found or forbidden")));
                respond(exchange, 200, OpenApiGenerator.toJson(body));
            } else if (parts.length == 4 && "DELETE".equals(method)) {
                pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> {
                            crudEngine.delete(plan, parts[3], x);
                            return null;
                        });
                respond(exchange, 204, "");
            } else if (parts.length == 5 && "GET".equals(method)) {
                // 一对多关系查询：GET /api/{table}/{id}/{relation}
                var relationOpt = plan.relation(parts[4]);
                if (relationOpt.isEmpty()) {
                    error[0] = true;
                    respond(exchange, 404, "{\"error\":\"UNKNOWN_RELATION\"}");
                    return;
                }
                var relation = relationOpt.get();
                ExecutionPlan childPlan = findPlanByModel(relation.childModel()).orElse(null);
                if (childPlan == null) {
                    error[0] = true;
                    respond(exchange, 404, "{\"error\":\"UNKNOWN_CHILD_MODEL\"}");
                    return;
                }
                Object body = pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> crudEngine.findChildren(plan, childPlan, relation, parts[3], x));
                respond(exchange, 200, OpenApiGenerator.toJson(body));
            } else {
                error[0] = true;
                respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
            }
            if (usageMeter != null) {
                usageMeter.recordRequest(ctx.tenantId(), tableName, 1);
                usageMeter.recordCompute(ctx.tenantId(), tableName,
                        (System.nanoTime() - handlerStart) / 1_000_000L);
            }
        } catch (BizException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        }
    }

    private AccessDecisionEngine.Request accessRequest(HttpExchange exchange, BizContext ctx,
                                                       String tableName, String method,
                                                       io.github.xiaoyi0424.hyperflow.spi.auth.Identity identity) {
        Set<String> roles = new HashSet<>();
        if (identity != null) {
            roles.addAll(identity.roles());
        } else {
            String header = exchange.getRequestHeaders().getFirst("X-Roles");
            if (header != null && !header.isBlank()) {
                for (String r : header.split(",")) {
                    roles.add(r.trim());
                }
            }
        }
        String env = identity == null ? exchange.getRequestHeaders().getFirst("X-Env") : null;
        return new AccessDecisionEngine.Request(ctx.userId(), roles, tableName, method,
                env == null ? "prod" : env);
    }

    private Optional<ExecutionPlan> findPlanByTable(String tableName) {
        return registeredPlans.stream().filter(p -> p.tableName().equals(tableName)).findFirst();
    }

    private Optional<ExecutionPlan> findPlanByModel(String modelName) {
        return registeredPlans.stream().filter(p -> p.modelName().equals(modelName)).findFirst();
    }

    private BizContext contextOf(HttpExchange exchange,
                                 io.github.xiaoyi0424.hyperflow.spi.auth.Identity identity) {
        String tenant;
        String user;
        String perm;
        String colPerm;
        if (identity != null) {
            // 认证身份优先：身份与权限一律来自已验签令牌，忽略客户端头
            tenant = identity.tenantId() == null || identity.tenantId().isBlank()
                    ? "default" : identity.tenantId();
            user = identity.userId() == null || identity.userId().isBlank()
                    ? "anonymous" : identity.userId();
            perm = identity.permissions().stream()
                    .filter(p -> p.startsWith("data:"))
                    .map(p -> p.substring(5))
                    .findFirst().orElse("self");
            colPerm = identity.permissions().contains("columns:all") ? "all" : "base";
        } else {
            tenant = exchange.getRequestHeaders().getFirst("X-Tenant-Id");
            user = exchange.getRequestHeaders().getFirst("X-User-Id");
            perm = exchange.getRequestHeaders().getFirst("X-Data-Perm");
            colPerm = exchange.getRequestHeaders().getFirst("X-Column-Perm");
        }
        String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
        Map<String, String> attrs = new HashMap<>();
        if (perm != null) {
            attrs.put("hf.dataPerm", perm);
        }
        if (colPerm != null) {
            attrs.put("hf.columnPerm", colPerm);
        }
        return new BizContext(
                tenant == null ? "default" : tenant,
                user == null ? "anonymous" : user,
                traceId == null ? "" : traceId,
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                attrs);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            if (bytes.length > 0) {
                out.write(bytes);
            }
        }
    }

    private record CrudCommand() implements io.github.xiaoyi0424.hyperflow.domain.command.Command {
    }
}
