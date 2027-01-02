package io.github.xiaoyi0424.hyperflow.adapters.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动态身份端点（补齐阶段 AM）：
 * <ul>
 *   <li>{@code POST /auth/login}：口令登录（公开），成功返回该用户 API 令牌与身份。</li>
 *   <li>{@code GET /auth/users}：用户目录摘要（fail-closed，仅 {@code admin} 角色可读；
 *       不返回令牌明文与口令哈希）。</li>
 * </ul>
 * 仅当宿主启用的认证器为 {@link FileUserDirectory} 时由启动器自动挂载。
 */
public final class AuthEndpoints {

    private AuthEndpoints() {
    }

    public static HttpHandler login(FileUserDirectory directory) {
        return exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
                return;
            }
            try {
                Map<String, Object> body = JsonCodec.parseObject(new String(
                        exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String username = text(body.get("username"));
                String password = text(body.get("password"));
                var identity = directory.authenticate(username, password);
                if (identity.isEmpty()) {
                    respond(exchange, 401, "{\"error\":\"INVALID_CREDENTIALS\"}");
                    return;
                }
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

    public static HttpHandler users(FileUserDirectory directory, TokenVerifier verifier) {
        return exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                respond(exchange, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
                return;
            }
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : auth;
            java.util.Optional<io.github.xiaoyi0424.hyperflow.spi.auth.Identity> identity =
                    token == null || token.isBlank()
                            ? java.util.Optional.empty() : verifier.verify(token);
            if (identity.isEmpty()) {
                respond(exchange, 401, "{\"error\":\"UNAUTHORIZED\"}");
                return;
            }
            if (!identity.get().roles().contains("admin")) {
                respond(exchange, 403, "{\"error\":\"FORBIDDEN\"}");
                return;
            }
            respond(exchange, 200, JsonCodec.write(Map.of("users", directory.userSummaries())));
        };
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
