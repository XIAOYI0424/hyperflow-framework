package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.ActionRegistry;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.business.BusinessGateway;
import io.github.xiaoyi0424.hyperflow.adapters.config.ModelConfigLoader;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.adapters.sequencer.FileSequencer;
import io.github.xiaoyi0424.hyperflow.adapters.sequencer.InMemorySequencer;
import io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.control.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;
import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.data.SequencerPort;
import io.github.xiaoyi0424.hyperflow.spi.governance.FieldMasker;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import io.github.xiaoyi0424.hyperflow.stability.trace.TraceStage;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 通用应用启动器：业务开发者只声明「业务模型 ModelDef + 业务动作 BusinessHandler」，
 * 由本类自动装配存储、稳定性管道（超时/舱壁/追踪/幂等/审计）、CRUD/OpenAPI、指标与探针、
 * 优雅停机以及业务动作 HTTP 路由 {@code POST /actions/{name}}。
 *
 * <pre>
 * HyperFlowApplication.Running app = HyperFlowApplication.builder()
 *         .withModel(orderModel)
 *         .withAction("order.create", createOrderHandler)                  // BusinessHandler&lt;JsonCommand, R&gt;
 *         .withAction("order.pay", payHandler, PayCommand::fromJson)       // 强类型命令 + 解码器
 *         .withFileStore(Path.of("data/hyperflow"))
 *         .start(8080);
 * </pre>
 */
public final class HyperFlowApplication {

    private HyperFlowApplication() {
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Running implements AutoCloseable {
        private final HttpServer server;
        private final int port;
        private final CrudHttpAdapter adapter;
        private final GracefulShutdown shutdown;
        private final BusinessGateway gateway;
        private final SequencerPort sequencer;

        private Running(HttpServer server, CrudHttpAdapter adapter, int port, GracefulShutdown shutdown,
                        BusinessGateway gateway, SequencerPort sequencer) {
            this.server = server;
            this.adapter = adapter;
            this.port = port;
            this.shutdown = shutdown;
            this.gateway = gateway;
            this.sequencer = sequencer;
        }

        public int port() {
            return port;
        }

        public CrudHttpAdapter adapter() {
            return adapter;
        }

        /** 业务网关：受治理数据查询与声明式规则校验的统一入口。 */
        public BusinessGateway gateway() {
            return gateway;
        }

        /** 宿主序列器：业务主键单调递增、重启不回退。 */
        public SequencerPort sequencer() {
            return sequencer;
        }

        public GracefulShutdown shutdown() {
            return shutdown;
        }

        public boolean drain(long timeoutMs) {
            return shutdown == null || shutdown.drain(timeoutMs);
        }

        @Override
        public void close() {
            drain(3_000);
            server.stop(0);
        }
    }

    private record ActionDef(String name, BusinessHandler<?, ?> handler,
                             Function<JsonCommand, ? extends Command> decoder) {
    }

    /** 应用装配器。 */
    public static final class Builder {
        private final List<ModelDef> models = new ArrayList<>();
        private final Map<String, ActionDef> actions = new LinkedHashMap<>();
        private final Map<String, HttpHandler> extraEndpoints = new LinkedHashMap<>();
        private final Map<String, Path> staticSites = new LinkedHashMap<>();
        private RecordStorePort store;
        private Path fileStoreDir;
        private FieldMasker masker;
        private CachePort cache;
        private SequencerPort sequencer;
        private List<StabilityStage> customStages;
        private TokenVerifier tokenVerifier;
        private String corsOrigin;
        private long timeoutSeconds = 5;
        private Path tlsKeystore;
        private String tlsKeystorePassword;
        private GlobalRateLimiter rateLimiter;

        public Builder withModel(ModelDef model) {
            models.add(Objects.requireNonNull(model, "model"));
            return this;
        }

        public Builder withModels(List<ModelDef> modelDefs) {
            Objects.requireNonNull(modelDefs, "models");
            for (ModelDef model : modelDefs) {
                withModel(model);
            }
            return this;
        }

        /** 从 JSON 配置文件加载模型声明（见 {@link ModelConfigLoader}）。 */
        public Builder withModelConfig(Path file) throws IOException {
            return withModels(ModelConfigLoader.load(file));
        }

        /** 从 JSON 字符串加载模型声明（见 {@link ModelConfigLoader}）。 */
        public Builder withModelConfigJson(String json) {
            return withModels(ModelConfigLoader.parse(json));
        }

        public Builder withStore(RecordStorePort recordStore) {
            this.store = Objects.requireNonNull(recordStore, "store");
            return this;
        }

        public Builder withFileStore(Path dir) {
            this.fileStoreDir = Objects.requireNonNull(dir, "dir");
            return this;
        }

        public Builder withMasker(FieldMasker fieldMasker) {
            this.masker = fieldMasker;
            return this;
        }

        /** 挂载缓存端口：模型声明 cacheTtlSec > 0 时启用单条查询读缓存与写失效。 */
        public Builder withCache(CachePort cachePort) {
            this.cache = cachePort;
            return this;
        }

        /** 挂载序列器：缺省时文件存储场景使用 FileSequencer（持久化），否则使用内存序列器。 */
        public Builder withSequencer(SequencerPort sequencerPort) {
            this.sequencer = Objects.requireNonNull(sequencerPort, "sequencer");
            return this;
        }

        public Builder withStages(List<StabilityStage> stages) {
            this.customStages = List.copyOf(Objects.requireNonNull(stages, "stages"));
            return this;
        }

        public Builder withTimeoutSeconds(long seconds) {
            if (seconds <= 0) {
                throw new IllegalArgumentException("timeoutSeconds must be > 0");
            }
            this.timeoutSeconds = seconds;
            return this;
        }

        /** 注册通用 JSON 命令的业务动作：处理器实现 BusinessHandler&lt;JsonCommand, R&gt;。 */
        public <R> Builder withAction(String name, BusinessHandler<JsonCommand, R> handler) {
            return addAction(name, handler, null);
        }

        /** 注册强类型命令的业务动作：由 decoder 把 JSON 命令转换为具体 Command。 */
        public <C extends Command, R> Builder withAction(String name, BusinessHandler<C, R> handler,
                                                         Function<JsonCommand, C> decoder) {
            return addAction(name, handler, decoder);
        }

        public Builder withEndpoint(String path, HttpHandler handler) {
            extraEndpoints.put(Objects.requireNonNull(path, "path"), Objects.requireNonNull(handler, "handler"));
            return this;
        }

        public Builder withTokenVerifier(TokenVerifier verifier) {
            this.tokenVerifier = Objects.requireNonNull(verifier, "verifier");
            return this;
        }

        public Builder withCors(String allowedOrigin) {
            this.corsOrigin = allowedOrigin;
            return this;
        }

        /** 启用内建 HTTPS（PKCS12/JKS 密钥库）；亦可通过 HYPERFLOW_TLS_KEYSTORE / _PASSWORD 环境变量配置。 */
        public Builder withTls(Path keystore, String keystorePassword) {
            this.tlsKeystore = Objects.requireNonNull(keystore, "keystore");
            this.tlsKeystorePassword = keystorePassword;
            return this;
        }

        /** 启用进程级全局限流（QPS 上限，桶容量与 QPS 相同）；亦可通过 HYPERFLOW_GLOBAL_RATE_LIMIT 配置。 */
        public Builder withGlobalRateLimit(double permitsPerSecond) {
            return withGlobalRateLimit(new GlobalRateLimiter(permitsPerSecond, permitsPerSecond));
        }

        /** 挂载自定义进程级全局限流器（令牌桶）。 */
        public Builder withGlobalRateLimit(GlobalRateLimiter limiter) {
            this.rateLimiter = Objects.requireNonNull(limiter, "limiter");
            return this;
        }

        public Builder withStaticSite(String prefix, Path dir) {
            String normalized = prefix.endsWith("/") ? prefix : prefix + "/";
            staticSites.put(normalized, Objects.requireNonNull(dir, "dir"));
            return this;
        }

        public Builder withWebDir(Path dir) {
            return withStaticSite("/demo/", dir);
        }

        private <C extends Command, R> Builder addAction(String name, BusinessHandler<C, R> handler,
                                                         Function<JsonCommand, C> decoder) {
            Objects.requireNonNull(name, "action name");
            Objects.requireNonNull(handler, "handler");
            actions.put(name, new ActionDef(name, handler, decoder));
            return this;
        }

        public Running start(int port) throws IOException {
            TokenVerifier effectiveVerifier = tokenVerifier != null
                    ? tokenVerifier
                    : resolveTokenVerifier(System.getenv());
            RecordStorePort actualStore = store;
            if (actualStore == null) {
                actualStore = fileStoreDir != null ? new FileRecordStore(fileStoreDir) : new InMemoryRecordStore();
            }
            // 存储监控（阶段 AR）：统一包装，/metrics 附带存储指标段
            io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore instrumentedStore =
                    actualStore instanceof io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore is
                            ? is : new io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore(actualStore);
            actualStore = instrumentedStore;
            MetricsRegistry metrics = new MetricsRegistry();
            TraceRecorder tracer = new TraceRecorder();
            List<StabilityStage> stages = customStages != null
                    ? customStages
                    : defaultStages(tracer, timeoutSeconds);
            CrudEngine engine = new CrudEngine(actualStore, new AttributePermissionProvider(), masker, cache);
            ExecutionPlanStore planStore = new InMemoryExecutionPlanStore();
            SequencerPort effectiveSequencer = sequencer != null
                    ? sequencer
                    : fileStoreDir != null
                            ? new FileSequencer(fileStoreDir.resolve("sequencer").resolve("sequences.dat"))
                            : new InMemorySequencer();
            BusinessGateway gateway = new BusinessGateway(planStore, engine);
            GracefulShutdown shutdown = new GracefulShutdown();
            CrudHttpAdapter adapter = new CrudHttpAdapter(planStore, engine, stages)
                    .withMetrics(metrics)
                    .withTracer(tracer)
                    .withGracefulShutdown(shutdown)
                    .withReadyProbe(() -> true);
            if (effectiveVerifier != null) {
                adapter.withTokenVerifier(effectiveVerifier);
                if (effectiveVerifier instanceof io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory users) {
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
            adapter.withStoreMetrics(instrumentedStore);
            GlobalRateLimiter effectiveLimiter = rateLimiter != null ? rateLimiter : resolveGlobalRateLimit(System.getenv());
            if (effectiveLimiter != null) {
                adapter.withGlobalRateLimit(effectiveLimiter);
            }
            javax.net.ssl.SSLContext sslContext = resolveSslContext(tlsKeystore, tlsKeystorePassword, System.getenv());
            if (corsOrigin != null && !corsOrigin.isBlank()) {
                adapter.withCors(corsOrigin);
            }
            for (Map.Entry<String, Path> site : staticSites.entrySet()) {
                Path dir = site.getValue();
                if (Files.isRegularFile(dir.resolve("index.html"))) {
                    adapter.withStaticSite(site.getKey(), dir);
                }
            }
            Path adminDir = Path.of("web-admin");
            if (!staticSites.containsKey("/admin/") && Files.isRegularFile(adminDir.resolve("index.html"))) {
                adapter.withStaticSite("/admin/", adminDir);
            }
            for (Map.Entry<String, HttpHandler> endpoint : extraEndpoints.entrySet()) {
                adapter.withEndpoint(endpoint.getKey(), endpoint.getValue());
            }
            for (ModelDef model : models) {
                ExecutionPlan plan = new ModelCompiler().compile(model);
                adapter.register(plan);
            }
            if (!actions.isEmpty()) {
                ActionRegistry registry = new ActionRegistry(new StabilityPipeline(stages));
                for (ActionDef def : actions.values()) {
                    registerAction(registry, def);
                }
                adapter.withEndpoint("/actions/", exchange -> handleAction(exchange, actions, registry,
                        metrics, tracer, shutdown, effectiveVerifier));
            }
            HttpServer server = adapter.start(port, sslContext);
            return new Running(server, adapter, server.getAddress().getPort(), shutdown, gateway, effectiveSequencer);
        }
    }

    /** 环境变量 HYPERFLOW_GLOBAL_RATE_LIMIT（QPS 上限）自动启用进程级全局限流。 */
    static GlobalRateLimiter resolveGlobalRateLimit(Map<String, String> env) {
        String qps = env.get("HYPERFLOW_GLOBAL_RATE_LIMIT");
        if (qps == null || qps.isBlank()) {
            return null;
        }
        double value = Double.parseDouble(qps.trim());
        return new GlobalRateLimiter(value, value);
    }

    /** 环境变量 HYPERFLOW_TLS_KEYSTORE / HYPERFLOW_TLS_KEYSTORE_PASSWORD 自动启用内建 HTTPS。 */
    static javax.net.ssl.SSLContext resolveSslContext(Path explicitKeystore, String explicitPassword,
                                                       Map<String, String> env) {
        Path keystore = explicitKeystore;
        String password = explicitPassword;
        if (keystore == null) {
            String fromEnv = env.get("HYPERFLOW_TLS_KEYSTORE");
            if (fromEnv != null && !fromEnv.isBlank()) {
                keystore = Path.of(fromEnv);
            }
        }
        if (password == null) {
            password = env.get("HYPERFLOW_TLS_KEYSTORE_PASSWORD");
        }
        return keystore == null ? null : TlsContextLoader.load(keystore, password);
    }

    /**
     * 安全基线：环境变量 HYPERFLOW_USERS_FILE 指向 JSON 用户目录时启用多用户认证
     * （每用户独立令牌/租户/权限）；否则 HYPERFLOW_API_TOKEN 非空时启用静态令牌认证，
     * 与 HyperFlowServer 保持一致；业务代码无需写任何认证装配代码。
     */
    static TokenVerifier resolveTokenVerifier(Map<String, String> env) {
        String usersFile = env.get("HYPERFLOW_USERS_FILE");
        if (usersFile != null && !usersFile.isBlank()) {
            return io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory.load(Path.of(usersFile));
        }
        String token = env.get("HYPERFLOW_API_TOKEN");
        if (token == null || token.isBlank()) {
            return null;
        }
        return new io.github.xiaoyi0424.hyperflow.adapters.auth.StaticTokenVerifier(
                token, env.get("HYPERFLOW_API_USER"), env.get("HYPERFLOW_API_TENANT"), null);
    }

    private static List<StabilityStage> defaultStages(TraceRecorder tracer, long timeoutSeconds) {
        CollectingAuditSink auditSink = new CollectingAuditSink();
        return List.of(
                new TimeoutStage(timeoutSeconds, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(16), 100, 2),
                new TraceStage(tracer, 3),
                IdempotencyStage.byRequestId(4),
                new AuditStage("hyperflow.action", auditSink, 5));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void registerAction(ActionRegistry registry, ActionDef def) {
        registry.register(def.name(), (BusinessHandler) def.handler());
    }

    private static void handleAction(HttpExchange exchange, Map<String, ActionDef> actions,
                                     ActionRegistry registry, MetricsRegistry metrics, TraceRecorder tracer,
                                     GracefulShutdown shutdown, TokenVerifier tokenVerifier) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String actionName = path.startsWith("/actions/") ? path.substring("/actions/".length()) : "";
        if (!"POST".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "POST");
            respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
            return;
        }
        ActionDef def = actions.get(actionName);
        if (actionName.isEmpty() || actionName.contains("/") || def == null) {
            respond(exchange, 404, "{\"error\":\"UNKNOWN_ACTION\",\"action\":"
                    + JsonCodec.write(actionName) + "}");
            return;
        }
        io.github.xiaoyi0424.hyperflow.spi.auth.Identity verifiedIdentity = null;
        if (tokenVerifier != null) {
            verifiedIdentity = verifyIdentity(exchange, tokenVerifier);
            if (verifiedIdentity == null) {
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
                return;
            }
        }
        if (shutdown != null && !shutdown.tryEnter()) {
            respond(exchange, 503, "{\"error\":\"SHUTTING_DOWN\"}");
            return;
        }
        long startNanos = System.nanoTime();
        boolean[] error = {false};
        try {
            String payload = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonCommand jsonCommand = new JsonCommand(
                    payload.isBlank() ? Map.of() : JsonCodec.parseObject(payload));
            Command command = def.decoder() != null ? def.decoder().apply(jsonCommand) : jsonCommand;
            Object result = registry.execute(actionName, command, contextOf(exchange, verifiedIdentity));
            if (result == null) {
                respond(exchange, 204, "");
            } else {
                respond(exchange, 200, JsonCodec.write(result));
            }
        } catch (BizException e) {
            error[0] = true;
            int status = switch (e.errorCode().code()) {
                case "STABILITY.TIMEOUT" -> 504;
                case "STABILITY.BULKHEAD_FULL" -> 429;
                default -> 400;
            };
            respond(exchange, status, "{\"error\":" + JsonCodec.write(e.errorCode().code())
                    + ",\"detail\":" + JsonCodec.write(String.valueOf(e.getMessage())) + "}");
        } catch (IllegalArgumentException e) {
            error[0] = true;
            respond(exchange, 400, "{\"error\":\"BAD_REQUEST\",\"detail\":"
                    + JsonCodec.write(String.valueOf(e.getMessage())) + "}");
        } catch (RuntimeException e) {
            error[0] = true;
            respond(exchange, 500, "{\"error\":\"INTERNAL\",\"detail\":\""
                    + e.getClass().getSimpleName() + "\"}");
        } finally {
            if (shutdown != null) {
                shutdown.exit();
            }
            long durationNanos = System.nanoTime() - startNanos;
            metrics.record(durationNanos / 1_000_000L, error[0]);
            String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            tracer.record("http:" + method + ":" + path, traceId == null ? "" : traceId, durationNanos, error[0]);
        }
    }

    private static io.github.xiaoyi0424.hyperflow.spi.auth.Identity verifyIdentity(
            HttpExchange exchange, TokenVerifier verifier) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : auth;
        return token == null || token.isBlank() ? null : verifier.verify(token).orElse(null);
    }

    private static BizContext contextOf(HttpExchange exchange,
                                        io.github.xiaoyi0424.hyperflow.spi.auth.Identity identity) {
        String tenant;
        String user;
        String perm;
        String colPerm;
        if (identity != null) {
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
}
