package io.github.xiaoyi0424.hyperflow.adapters.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 动态身份端点（补齐阶段 AM / AT）：
 * <ul>
 *   <li>{@code POST /auth/login}：口令登录（公开），失败窗口限流（防暴力破解）+ 审计。</li>
 *   <li>{@code GET /auth/users}：用户目录摘要（fail-closed，仅 {@code admin} 角色可读；
 *       不返回令牌明文与口令哈希）。</li>
 *   <li>{@code POST /auth/users}：创建用户（admin；返回一次性生成的 API 令牌）。</li>
 *   <li>{@code DELETE /auth/users/{userId}}：移除用户（admin；最后一个用户不可删）。</li>
 *   <li>{@code POST /auth/users/{userId}/password}：重置口令（admin）。</li>
 *   <li>{@code GET /auth/audit}：登录审计事件（admin；不含口令内容）。</li>
 * </ul>
 * 仅当宿主启用的认证器为 {@link FileUserDirectory} 时由启动器自动挂载。
 */
public final class AuthEndpoints {

    private AuthEndpoints() {
    }

    /** 默认装配：独立限流器与审计日志（测试便利入口）。 */
    public static HttpHandler login(FileUserDirectory directory) {
        return login(directory, new LoginRateLimiter(), new LoginAuditLog());
    }

    /** 口令登录：限流（429）→ 认证（401/200）→ 审计记录（不含口令）。 */
    public static HttpHandler login(FileUserDirectory directory, LoginRateLimiter limiter,
                                    LoginAuditLog audit) {
        return exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
                return;
            }
            String remoteAddr = exchange.getRemoteAddress() == null
                    ? "" : String.valueOf(exchange.getRemoteAddress().getAddress());
            try {
                Map<String, Object> body = JsonCodec.parseObject(new String(
                        exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String username = text(body.get("username"));
                String password = text(body.get("password"));
                if (!limiter.tryAcquire(username)) {
                    audit.record(username, false, remoteAddr, "RATE_LIMITED");
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("error", "RATE_LIMITED");
                    out.put("retryAfterMs", limiter.retryAfterMs(username));
                    respond(exchange, 429, JsonCodec.write(out));
                    return;
                }
                var identity = directory.authenticate(username, password);
                if (identity.isEmpty()) {
                    limiter.recordFailure(username);
                    audit.record(username, false, remoteAddr, "INVALID_CREDENTIALS");
                    respond(exchange, 401, "{\"error\":\"INVALID_CREDENTIALS\"}");
                    return;
                }
                limiter.recordSuccess(username);
                audit.record(username, true, remoteAddr, null);
                String token = directory.tokenOf(username).orElse("");
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("token", token);
                out.put("userId", identity.get().userId());
                out.put("tenantId", identity.get().tenantId());
                out.put("roles", identity.get().roles());
                out.put("permissions", identity.get().permissions());
                respond(exchange, 200, JsonCodec.write(out));
            } catch (IllegalArgumentException e) {
                respond(exchange, 400, "{\"error\":\"INVALID_REQUEST\"}");
            }
        };
    }

    /** 用户目录摘要（GET，admin-only，不回显令牌/哈希）。 */
    public static HttpHandler users(FileUserDirectory directory, TokenVerifier verifier) {
        return userAdmin(directory, verifier);
    }

    /**
     * 用户管控（admin-only）：GET 列表 / POST 创建 / DELETE {@code /auth/users/{userId}} /
     * POST {@code /auth/users/{userId}/password}。挂载于 {@code /auth/users} 与 {@code /auth/users/}。
     */
    public static HttpHandler userAdmin(FileUserDirectory directory, TokenVerifier verifier) {
        return exchange -> {
            Identity admin = requireAdmin(exchange, verifier);
            if (admin == null) {
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            try {
                if ("/auth/users".equals(path) || "/auth/users/".equals(path)) {
                    if ("GET".equals(method)) {
                        respond(exchange, 200, JsonCodec.write(Map.of("users", directory.userSummaries())));
                        return;
                    }
                    if ("POST".equals(method)) {
                        handleCreate(exchange, directory);
                        return;
                    }
                    exchange.getResponseHeaders().set("Allow", "GET, POST");
                    respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
                    return;
                }
                String rest = path.startsWith("/auth/users/") ? path.substring("/auth/users/".length()) : "";
                if (rest.endsWith("/password") && "POST".equals(method)) {
                    String userId = rest.substring(0, rest.length() - "/password".length());
                    handlePasswordReset(exchange, directory, userId);
                    return;
                }
                if ("DELETE".equals(method) && !rest.isBlank() && !rest.contains("/")) {
                    directory.removeUser(rest);
                    respond(exchange, 200, JsonCodec.write(Map.of("removed", true, "userId", rest)));
                    return;
                }
                respond(exchange, 404, "{\"error\":\"NOT_FOUND\"}");
            } catch (UnsupportedOperationException e) {
                respond(exchange, 501, "{\"error\":\"NOT_SUPPORTED\",\"detail\":"
                        + JsonCodec.write(String.valueOf(e.getMessage())) + "}");
            } catch (IllegalArgumentException e) {
                respond(exchange, 400, "{\"error\":\"INVALID_REQUEST\",\"detail\":"
                        + JsonCodec.write(String.valueOf(e.getMessage())) + "}");
            }
        };
    }

    /** 登录审计事件（GET，admin-only；不含口令内容）。 */
    public static HttpHandler audit(LoginAuditLog audit, TokenVerifier verifier) {
        return exchange -> {
            Identity admin = requireAdmin(exchange, verifier);
            if (admin == null) {
                return;
            }
            respond(exchange, 200, JsonCodec.write(Map.of("events", audit.recent())));
        };
    }

    private static void handleCreate(HttpExchange exchange, FileUserDirectory directory) throws IOException {
        Map<String, Object> body = JsonCodec.parseObject(new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String userId = text(body.get("userId"));
        String tenantId = text(body.get("tenantId"));
        String password = text(body.get("password"));
        if (userId == null || userId.isBlank() || tenantId == null || tenantId.isBlank()
                || password == null || password.isBlank()) {
            respond(exchange, 400, "{\"error\":\"INVALID_REQUEST\",\"detail\":\"userId/tenantId/password required\"}");
            return;
        }
        String token = directory.createUser(userId, tenantId,
                Set.copyOf(strings(body.get("roles"))), Set.copyOf(strings(body.get("permissions"))),
                password);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", true);
        out.put("userId", userId);
        out.put("tenantId", tenantId);
        out.put("token", token);
        out.put("note", "Token is shown once and never stored in summaries or audit");
        respond(exchange, 201, JsonCodec.write(out));
    }

    private static void handlePasswordReset(HttpExchange exchange, FileUserDirectory directory,
                                            String userId) throws IOException {
        Map<String, Object> body = JsonCodec.parseObject(new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String newPassword = text(body.get("newPassword"));
        if (newPassword == null || newPassword.isBlank()) {
            respond(exchange, 400, "{\"error\":\"INVALID_REQUEST\",\"detail\":\"newPassword required\"}");
            return;
        }
        directory.resetPassword(userId, newPassword);
        respond(exchange, 200, JsonCodec.write(Map.of("reset", true, "userId", userId)));
    }

    /** admin 鉴权：401/403 已响应时返回 null。 */
    private static Identity requireAdmin(HttpExchange exchange, TokenVerifier verifier) throws IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : auth;
        Optional<Identity> identity = token == null || token.isBlank()
                ? Optional.empty() : verifier.verify(token);
        if (identity.isEmpty()) {
            try {
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
            } catch (IOException ignored) {
                // 响应失败以鉴权结果为准
            }
            return null;
        }
        if (!identity.get().roles().contains("admin")) {
            try {
                respond(exchange, 403, "{\"error\":\"FORBIDDEN\"}");
            } catch (IOException ignored) {
                // 响应失败以鉴权结果为准
            }
            return null;
        }
        return identity.get();
    }

    private static List<String> strings(Object raw) {
        List<String> out = new java.util.ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item));
                }
            }
        }
        return out;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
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
