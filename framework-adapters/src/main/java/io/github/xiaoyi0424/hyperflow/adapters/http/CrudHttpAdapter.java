package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 自动 CRUD HTTP 适配器（基于 JDK 内置 HttpServer，零第三方依赖）。
 * 声明一个 Model 即自动暴露 REST CRUD + OpenAPI，无需手写 Controller。
 * 所有请求经 StabilityPipeline（含 P0 超时/舱壁）执行。
 */
public final class CrudHttpAdapter {
    private final ExecutionPlanStore planStore;
    private final CrudEngine crudEngine;
    private final StabilityPipeline pipeline;
    private final List<ExecutionPlan> registeredPlans = new java.util.concurrent.CopyOnWriteArrayList<>();

    public CrudHttpAdapter(ExecutionPlanStore planStore, CrudEngine crudEngine,
                           List<StabilityStage> stages) {
        this.planStore = planStore;
        this.crudEngine = crudEngine;
        this.pipeline = new StabilityPipeline(stages);
    }

    public HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", this::handleApi);
        server.createContext("/openapi.json", this::handleOpenApi);
        server.start();
        return server;
    }

    private void handleOpenApi(HttpExchange exchange) throws IOException {
        respond(exchange, 200, OpenApiGenerator.toJson(OpenApiGenerator.generate(registeredPlans)));
    }

    public void register(ExecutionPlan plan) {
        planStore.put(plan);
        registeredPlans.removeIf(p -> p.modelName().equals(plan.modelName()));
        registeredPlans.add(plan);
    }

    private void handleApi(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath(); // /api/t_order 或 /api/t_order/{id}
            String[] parts = path.split("/");
            if (parts.length < 3) {
                respond(exchange, 404, "{\"error\":\"NOT_FOUND\"}");
                return;
            }
            String tableName = parts[2];
            ExecutionPlan plan = findPlanByTable(tableName)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown model table: " + tableName));
            BizContext ctx = contextOf(exchange);
            String method = exchange.getRequestMethod();

            if (parts.length == 3 && "GET".equals(method)) {
                Object body = pipeline.execute(new CrudCommand(), ctx,
                        (c, x) -> crudEngine.list(plan, x));
                respond(exchange, 200, OpenApiGenerator.toJson(body));
            } else if (parts.length == 3 && "POST".equals(method)) {
                String payload = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> parsed = parseSimpleJson(payload);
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
                respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
            }
        } catch (BizException e) {
            int status = switch (e.errorCode().code()) {
                case "STABILITY.TIMEOUT" -> 504;
                case "STABILITY.BULKHEAD_FULL" -> 429;
                default -> 400;
            };
            respond(exchange, status, "{\"error\":\"" + e.errorCode().code() + "\"}");
        } catch (IllegalArgumentException e) {
            respond(exchange, 400, "{\"error\":\"" + e.getMessage() + "\"}");
        }
    }

    private Optional<ExecutionPlan> findPlanByTable(String tableName) {
        return registeredPlans.stream().filter(p -> p.tableName().equals(tableName)).findFirst();
    }

    private BizContext contextOf(HttpExchange exchange) {
        String tenant = exchange.getRequestHeaders().getFirst("X-Tenant-Id");
        String user = exchange.getRequestHeaders().getFirst("X-User-Id");
        String perm = exchange.getRequestHeaders().getFirst("X-Data-Perm");
        String colPerm = exchange.getRequestHeaders().getFirst("X-Column-Perm");
        java.util.Map<String, String> attrs = new java.util.HashMap<>();
        if (perm != null) {
            attrs.put("hf.dataPerm", perm);
        }
        if (colPerm != null) {
            attrs.put("hf.columnPerm", colPerm);
        }
        return new BizContext(
                tenant == null ? "default" : tenant,
                user == null ? "anonymous" : user,
                "",
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                attrs);
    }

    /** 极简 JSON 对象解析（扁平键值，MVP 用；后续替换为 Jackson）。 */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseSimpleJson(String json) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        String s = json.trim();
        if (!s.startsWith("{") || !s.endsWith("}")) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        String inner = s.substring(1, s.length() - 1).trim();
        if (inner.isEmpty()) {
            return map;
        }
        for (String pair : inner.split(",")) {
            int idx = pair.indexOf(':');
            if (idx < 0) {
                continue;
            }
            String key = pair.substring(0, idx).trim().replace("\"", "");
            String val = pair.substring(idx + 1).trim();
            map.put(key, parseValue(val));
        }
        return map;
    }

    private static Object parseValue(String val) {
        if (val.startsWith("\"") && val.endsWith("\"")) {
            return val.substring(1, val.length() - 1);
        }
        if ("true".equals(val) || "false".equals(val)) {
            return Boolean.parseBoolean(val);
        }
        try {
            return Long.parseLong(val);
        } catch (NumberFormatException ignored) {
            try {
                return Double.parseDouble(val);
            } catch (NumberFormatException e) {
                return val;
            }
        }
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
