package io.github.xiaoyi0424.hyperflow.plugins.mcp.transport;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.McpServer;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryPort;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpTransportGuard;
import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** HTTP MCP 传输契约、鉴权与有界请求测试。 */
class McpHttpTransportTest {

    private static final String INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}";

    private static McpGovernance governance(List<Map<String, Object>> audits) {
        return new McpGovernance() {
            @Override
            public boolean authorize(Identity caller, String tool) {
                return caller != null && caller.permissions().contains("mcp." + tool);
            }

            @Override
            public <C extends io.github.xiaoyi0424.hyperflow.domain.command.Command, R> R execute(
                    String action, C command, BizContext context,
                    io.github.xiaoyi0424.hyperflow.spi.BusinessHandler<C, R> handler) {
                return handler.handle(command, context);
            }

            @Override
            public void audit(Map<String, Object> event) {
                audits.add(event);
            }
        };
    }

    private static McpServer server(McpGovernance governance) {
        return McpServer.builtin(governance, new InMemoryExecutionPlanStore(),
                new PolicyPort() {
                    @Override
                    public Optional<String> get(String action, String key) {
                        return Optional.empty();
                    }

                    @Override
                    public void set(String action, String key, String value) {
                    }

                    @Override
                    public Map<String, String> snapshot(String action) {
                        return Map.of();
                    }
                },
                (RecordQueryPort) (model, ctx) -> List.of());
    }

    @Test
    void httpMcpAuthHealthAndBodyLimit() throws Exception {
        List<Map<String, Object>> audits = new ArrayList<>();
        McpGovernance governance = governance(audits);
        AtomicInteger guarded = new AtomicInteger();
        McpTransportGuard guard = new McpTransportGuard() {
            @Override
            public <R> R guard(String action, BizContext context, java.util.function.Supplier<R> body) {
                guarded.incrementAndGet();
                return body.get();
            }
        };
        TokenVerifier verifier = token -> "good-token".equals(token)
                ? Optional.of(new Identity("alice", "t1", Set.of(), Set.of("mcp.model.list")))
                : Optional.empty();
        McpHttpTransport transport = new McpHttpTransport(server(governance),
                new BearerTokenIdentityResolver(verifier), guard, governance, 1024);
        transport.start(0);
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + transport.port();
        try {
            HttpResponse<String> health = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp/health"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"status\":\"UP\""));

            HttpResponse<String> unauth = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .POST(HttpRequest.BodyPublishers.ofString(INIT)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauth.statusCode());
            assertTrue(unauth.body().contains("-32001"));
            assertTrue(audits.stream().anyMatch(a -> "MCP_TRANSPORT_UNAUTHORIZED".equals(a.get("kind"))));

            HttpResponse<String> badMethod = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer bad-token")
                    .POST(HttpRequest.BodyPublishers.ofString(INIT)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, badMethod.statusCode());

            HttpResponse<String> init = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer good-token")
                    .header("X-Request-Id", "http-req-1")
                    .header("X-Data-Perm", "all") // 客户端权限头必须被忽略
                    .POST(HttpRequest.BodyPublishers.ofString(INIT)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, init.statusCode());
            assertTrue(init.body().contains("2024-11-05"));

            HttpResponse<String> tools = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer good-token")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tools.statusCode());
            assertTrue(tools.body().contains("model.list"));
            assertFalse(tools.body().contains("policy.set"), "按调用者权限过滤工具");
            assertEquals(2, guarded.get(), "传输层请求经守护管道");

            String oversized = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"ai.draft\",\"arguments\":{\"requirement\":\""
                    + "x".repeat(1500) + "\"}}}";
            HttpResponse<String> tooLarge = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer good-token")
                    .POST(HttpRequest.BodyPublishers.ofString(oversized))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(413, tooLarge.statusCode());
            assertTrue(tooLarge.body().contains("-32002"));
            assertTrue(audits.stream().anyMatch(a -> "MCP_TRANSPORT_BODY_TOO_LARGE".equals(a.get("kind"))));

            HttpResponse<String> getMcp = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer good-token").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(405, getMcp.statusCode());
        } finally {
            transport.stop();
        }
    }
}
