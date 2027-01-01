package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 X 验收：通用启动器 HyperFlowApplication 仅凭「模型 + 动作」装配可运行服务，
 * 业务动作经 POST /actions/{name} 接入同一稳定性管道与认证门控。
 */
class StageXApplicationTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private static ModelDef productModel() {
        return new ModelDef("Product", 1, true, "owner_user_id", 0,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("name", FieldType.STRING).required(),
                        FieldDef.of("price", FieldType.DECIMAL)));
    }

    private HttpRequest.Builder req(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all");
    }

    private HttpResponse<String> post(String base, String path, String body) throws Exception {
        return client.send(req(base + path).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void customModelAndActionsRunThroughGenericBootstrap() throws Exception {
        BusinessHandler<JsonCommand, Map<String, Object>> echo = (cmd, ctx) -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tenant", ctx.tenantId());
            out.put("user", ctx.userId());
            out.put("name", cmd.requiredString("name"));
            return out;
        };
        record AdjustStock(long productId, int delta) implements Command {
        }
        BusinessHandler<AdjustStock, Map<String, Object>> adjust = (cmd, ctx) ->
                Map.of("productId", cmd.productId(), "delta", cmd.delta());

        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(productModel())
                .withAction("echo", echo)
                .withAction("adjust-stock", adjust,
                        cmd -> new AdjustStock(cmd.requiredLong("productId"),
                                (int) cmd.requiredLong("delta")))
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            assertEquals(200, client.send(req(base + "/health/live").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, client.send(req(base + "/health/ready").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            HttpResponse<String> created = post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"phone\",\"price\":99.5}");
            assertEquals(201, created.statusCode());
            assertTrue(created.body().contains("\"tenant_id\":\"t1\""));

            HttpResponse<String> list = client.send(req(base + "/api/t_product").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, list.statusCode());
            assertTrue(list.body().contains("phone"));

            HttpResponse<String> echoed = post(base, "/actions/echo", "{\"name\":\"hello\"}");
            assertEquals(200, echoed.statusCode());
            assertTrue(echoed.body().contains("\"tenant\":\"t1\""));
            assertTrue(echoed.body().contains("\"user\":\"alice\""));
            assertTrue(echoed.body().contains("\"name\":\"hello\""));

            HttpResponse<String> adjusted = post(base, "/actions/adjust-stock",
                    "{\"productId\":7,\"delta\":-2}");
            assertEquals(200, adjusted.statusCode());
            assertTrue(adjusted.body().contains("\"productId\":7"));
            assertTrue(adjusted.body().contains("\"delta\":-2"));

            assertEquals(404, post(base, "/actions/unknown", "{}").statusCode());
            assertEquals(405, client.send(req(base + "/actions/echo").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(400, post(base, "/actions/echo", "{}").statusCode());

            HttpResponse<String> metrics = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("hyperflow_traffic"));
        }
    }

    @Test
    void tokenVerifierProtectsCrudAndActions() throws Exception {
        BusinessHandler<JsonCommand, Map<String, Object>> ping = (cmd, ctx) -> Map.of("pong", true);
        TokenVerifier verifier = token -> "secret".equals(token)
                ? Optional.of(new Identity("alice", "t1", Set.of("user"), Set.of()))
                : Optional.empty();

        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(productModel())
                .withAction("ping", ping)
                .withTokenVerifier(verifier)
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            assertEquals(401, post(base, "/actions/ping", "{}").statusCode());
            assertEquals(401, post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"x\",\"price\":1}").statusCode());

            HttpResponse<String> okAction = postWithAuth(base, "/actions/ping", "{}");
            assertEquals(200, okAction.statusCode());
            assertTrue(okAction.body().contains("\"pong\":true"));

            HttpResponse<String> okCrud = postWithAuth(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"x\",\"price\":1}");
            assertEquals(201, okCrud.statusCode());
        }
    }

    @Test
    void envTokenBaselineAppliesWithoutBusinessCodeChanges() {
        assertNull(HyperFlowApplication.resolveTokenVerifier(Map.of()),
                "未设置令牌时保持显式装配语义");
        TokenVerifier verifier = HyperFlowApplication.resolveTokenVerifier(Map.of(
                "HYPERFLOW_API_TOKEN", "env-secret",
                "HYPERFLOW_API_USER", "alice",
                "HYPERFLOW_API_TENANT", "t1"));
        assertNotNull(verifier);
        assertFalse(verifier.verify("bad").isPresent());
        Identity identity = verifier.verify("env-secret").orElseThrow();
        assertEquals("alice", identity.userId());
        assertEquals("t1", identity.tenantId());
    }

    private HttpResponse<String> postWithAuth(String base, String path, String body) throws Exception {
        return client.send(req(base + path)
                        .header("Authorization", "Bearer secret")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
