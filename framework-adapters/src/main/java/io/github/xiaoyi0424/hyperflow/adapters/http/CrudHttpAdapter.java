package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.control.finops.ResourceQuotaManager;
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
    private java.util.function.BooleanSupplier readyProbe;
    private final Map<String, HttpHandler> extraEndpoints = new java.util.LinkedHashMap<>();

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

    /** 停止接收新请求并等待在途请求排空；未配置优雅停机时返回 true。 */
    public boolean drain(long timeoutMs) {
        return shutdown == null || shutdown.drain(timeoutMs);
    }

    public HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", this::handleApi);
        server.createContext("/openapi.json", this::handleOpenApi);
        server.createContext("/metrics", this::handleMetrics);
        server.createContext("/health/live", exchange -> respond(exchange, 200, "{\"status\":\"UP\"}"));
        server.createContext("/health/ready", exchange -> {
            boolean accepting = shutdown == null || shutdown.accepting();
            boolean externalReady = readyProbe == null || readyProbe.getAsBoolean();
            boolean ready = accepting && externalReady;
            respond(exchange, ready ? 200 : 503,
                    ready ? "{\"status\":\"READY\"}"
                            : "{\"status\":\"" + (accepting ? "UNHEALTHY" : "DRAINING") + "\"}");
        });
        for (Map.Entry<String, HttpHandler> entry : extraEndpoints.entrySet()) {
            server.createContext(entry.getKey(), entry.getValue());
        }
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "hyperflow-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        return server;
    }

    private void handleOpenApi(HttpExchange exchange) throws IOException {
        respond(exchange, 200, OpenApiGenerator.toJson(OpenApiGenerator.generate(registeredPlans)));
    }

    private void handleMetrics(HttpExchange exchange) throws IOException {
        String text = metrics == null
                ? "# hyperflow metrics not configured\n"
                : new PrometheusTextExporter().render(metrics.snapshot(), "hyperflow");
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
            respond(exchange, 400, "{\"error\":\"" + e.getMessage() + "\"}");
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
        BizContext ctx = contextOf(exchange);
        String method = exchange.getRequestMethod();

        // JWT 令牌校验（可选）：配置后无有效 Bearer token 即 401
        if (tokenVerifier != null) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : auth;
            if (token == null || token.isBlank() || tokenVerifier.verify(token).isEmpty()) {
                error[0] = true;
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
                return;
            }
        }

        // 访问决策（可选）：默认拒绝，策略命中才放行
        if (accessControl != null && !accessControl.decide(accessRequest(exchange, ctx, tableName, method))) {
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
                                                       String tableName, String method) {
        Set<String> roles = new HashSet<>();
        String header = exchange.getRequestHeaders().getFirst("X-Roles");
        if (header != null && !header.isBlank()) {
            for (String r : header.split(",")) {
                roles.add(r.trim());
            }
        }
        String env = exchange.getRequestHeaders().getFirst("X-Env");
        return new AccessDecisionEngine.Request(ctx.userId(), roles, tableName, method,
                env == null ? "prod" : env);
    }

    private Optional<ExecutionPlan> findPlanByTable(String tableName) {
        return registeredPlans.stream().filter(p -> p.tableName().equals(tableName)).findFirst();
    }

    private BizContext contextOf(HttpExchange exchange) {
        String tenant = exchange.getRequestHeaders().getFirst("X-Tenant-Id");
        String user = exchange.getRequestHeaders().getFirst("X-User-Id");
        String perm = exchange.getRequestHeaders().getFirst("X-Data-Perm");
        String colPerm = exchange.getRequestHeaders().getFirst("X-Column-Perm");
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
