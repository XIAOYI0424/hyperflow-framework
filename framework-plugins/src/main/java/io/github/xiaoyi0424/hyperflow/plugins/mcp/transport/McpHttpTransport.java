package io.github.xiaoyi0424.hyperflow.plugins.mcp.transport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.McpServer;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTransport;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTransportGuard;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * HTTP/SSE 兼容的 MCP 传输适配器（纯 JDK HttpServer，零第三方依赖）。
 *
 * <p>安全约束：
 * <ul>
 *   <li>身份仅来自 Authorization Bearer + TokenVerifier，禁止客户端自报身份或权限头；</li>
 *   <li>请求体有界，超限快速拒绝；</li>
 *   <li>每次请求经 McpTransportGuard 进入同一 StabilityPipeline，传输层故障不影响其他租户；</li>
 *   <li>鉴权失败、限流与超时均返回标准 JSON-RPC 错误并审计。</li>
 * </ul>
 */
public final class McpHttpTransport implements McpTransport {
    public static final int DEFAULT_MAX_BODY_BYTES = 64 * 1024;
    public static final String MCP_PATH = "/mcp";
    public static final String HEALTH_PATH = "/mcp/health";

    private final McpServer server;
    private final BearerTokenIdentityResolver resolver;
    private final McpTransportGuard guard;
    private final McpGovernance governance;
    private final int maxBodyBytes;
    private HttpServer httpServer;

    public McpHttpTransport(McpServer server, BearerTokenIdentityResolver resolver,
                            McpTransportGuard guard, McpGovernance governance) {
        this(server, resolver, guard, governance, DEFAULT_MAX_BODY_BYTES);
    }

    public McpHttpTransport(McpServer server, BearerTokenIdentityResolver resolver,
                            McpTransportGuard guard, McpGovernance governance, int maxBodyBytes) {
        this.server = Objects.requireNonNull(server, "server");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.governance = Objects.requireNonNull(governance, "governance");
        if (maxBodyBytes < 1) {
            throw new IllegalArgumentException("maxBodyBytes must be positive");
        }
        this.maxBodyBytes = maxBodyBytes;
    }

    public HttpServer start(int port) throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress(port), 0);
        httpServer.createContext(MCP_PATH, this::handleMcp);
        httpServer.createContext(HEALTH_PATH, this::handleHealth);
        httpServer.start();
        return httpServer;
    }

    @Override
    public int port() {
        if (httpServer == null) {
            throw new IllegalStateException("Transport not started");
        }
        return httpServer.getAddress().getPort();
    }

    @Override
    public void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
    }

    @Override
    public String handleRaw(String rawJson, Identity identity, BizContext context) {
        return guard.guard("mcp.transport", context, () -> server.handle(rawJson, identity, context));
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, rpcError(null, -32600, "Method not allowed"));
            return;
        }
        respond(exchange, 200, JsonCodec.toJson(Map.of(
                "status", "UP",
                "plugin", server.name(),
                "version", server.version())));
    }

    private void handleMcp(HttpExchange exchange) throws IOException {
        Object id = null;
        try {
            if (!"POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 405, rpcError(null, -32600, "Method not allowed"));
                return;
            }
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            Identity identity = resolver.resolve(auth).orElse(null);
            if (identity == null) {
                governance.audit(Map.of("kind", "MCP_TRANSPORT_UNAUTHORIZED",
                        "path", MCP_PATH, "remote", exchange.getRemoteAddress().toString()));
                respond(exchange, 401, rpcError(null, -32001, "UNAUTHORIZED"));
                return;
            }
            byte[] raw = exchange.getRequestBody().readAllBytes();
            if (raw.length > maxBodyBytes) {
                governance.audit(Map.of("kind", "MCP_TRANSPORT_BODY_TOO_LARGE",
                        "userId", identity.userId(), "bytes", raw.length));
                respond(exchange, 413, rpcError(null, -32002, "PAYLOAD_TOO_LARGE"));
                return;
            }
            String body = new String(raw, StandardCharsets.UTF_8);
            id = extractId(body);
            BizContext context = contextOf(exchange, identity);
            String response = handleRaw(body, identity, context);
            respond(exchange, 200, response);
        } catch (BizException e) {
            int status = switch (e.errorCode().code()) {
                case "STABILITY.TIMEOUT" -> 504;
                case "STABILITY.BULKHEAD_FULL", "STABILITY.RATE_LIMITED" -> 429;
                default -> 400;
            };
            respond(exchange, status, rpcError(id, -32000, e.errorCode().code()));
        } catch (IllegalArgumentException e) {
            respond(exchange, 400, rpcError(id, -32700, e.getMessage()));
        } catch (RuntimeException e) {
            governance.audit(Map.of("kind", "MCP_TRANSPORT_ERROR",
                    "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
            respond(exchange, 500, rpcError(id, -32603, "INTERNAL_ERROR"));
        }
    }

    private static BizContext contextOf(HttpExchange exchange, Identity identity) {
        String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
        String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
        // 只接收链路标识；数据权限与列级权限由宿主 PermissionProvider 基于身份注入，禁止客户端传入。
        return new BizContext(
                identity.tenantId(),
                identity.userId(),
                traceId == null || traceId.isBlank() ? UUID.randomUUID().toString() : traceId,
                requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId,
                Map.of());
    }

    private static Object extractId(String body) {
        try {
            Object parsed = JsonCodec.parse(body);
            if (parsed instanceof Map<?, ?> map && map.containsKey("id")) {
                return map.get("id");
            }
        } catch (RuntimeException ignored) {
            // 解析错误由 McpServer 统一返回 -32700
        }
        return null;
    }

    private static String rpcError(Object id, int code, String message) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("error", Map.of("code", code, "message", message));
        return JsonCodec.toJson(out);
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
