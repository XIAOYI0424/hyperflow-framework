package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 AA 安全回归：认证身份必须作为 BizContext 唯一来源，
 * 客户端伪造 X-User-Id / X-Tenant-Id / X-Data-Perm / X-Roles 不得越权。
 */
class StageAAIdentityBindingTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private static final String MODEL = """
            {"name":"Order","version":1,"tenantScoped":true,"dataPermField":"owner_user_id",
             "fields":[
               {"name":"id","type":"LONG","primaryKey":true},
               {"name":"tenant_id","type":"STRING","required":true},
               {"name":"owner_user_id","type":"STRING","required":true},
               {"name":"amount","type":"DECIMAL","required":true}
             ]}
            """;

    private static TokenVerifier verifier() {
        return token -> switch (token) {
            case "tk-alice" -> Optional.of(new Identity("alice", "t1", Set.of("user"), Set.of("data:self")));
            case "tk-bob" -> Optional.of(new Identity("bob", "t2", Set.of("user"), Set.of()));
            default -> Optional.empty();
        };
    }

    private HttpResponse<String> send(String base, String method, String path, String token,
                                      String spoofTenant, String spoofUser, String spoofPerm, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + token)
                .header("X-Tenant-Id", spoofTenant)
                .header("X-User-Id", spoofUser)
                .header("X-Data-Perm", spoofPerm)
                .header("X-Roles", "admin");
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        return client.send(b.method(method,
                body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void spoofedIdentityHeadersCannotBypassRowOrTenantIsolation() throws Exception {
        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfigJson(MODEL)
                .withTokenVerifier(verifier())
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            // alice 创建订单（伪造头全部指向 bob/t2/all，应被忽略）
            assertEquals(201, send(base, "POST", "/api/t_order", "tk-alice", "t2", "bob", "all",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"amount\":10}").statusCode());

            // bob 创建订单（伪造头指向 t1/alice，应被忽略）
            assertEquals(201, send(base, "POST", "/api/t_order", "tk-bob", "t1", "alice", "all",
                    "{\"id\":2,\"owner_user_id\":\"bob\",\"amount\":20}").statusCode());

            // alice 带伪造 X-Data-Perm: all / X-User-Id: bob / X-Tenant-Id: t2 查询，
            // 只能看到自己的记录（tenant_id=t1, owner=alice），看不到 bob 的记录
            HttpResponse<String> aliceList = send(base, "GET", "/api/t_order", "tk-alice",
                    "t2", "bob", "all", null);
            assertEquals(200, aliceList.statusCode());
            assertTrue(aliceList.body().contains("\"id\":1"), "应能看到自身订单");
            assertFalse(aliceList.body().contains("\"id\":2"), "伪造头不得越权看到他人订单");
            assertTrue(aliceList.body().contains("\"tenant_id\":\"t1\""), "租户应来自令牌而非伪造头");

            // bob 带伪造 X-Tenant-Id: t1 查询，只能看到自己的 t2 记录
            HttpResponse<String> bobList = send(base, "GET", "/api/t_order", "tk-bob",
                    "t1", "alice", "all", null);
            assertEquals(200, bobList.statusCode());
            assertTrue(bobList.body().contains("\"id\":2"));
            assertFalse(bobList.body().contains("\"id\":1"));

            // 无令牌 / 非法令牌 401
            assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(401, send(base, "GET", "/api/t_order", "bad", "t1", "alice", "all", null)
                    .statusCode());
        }
    }
}
