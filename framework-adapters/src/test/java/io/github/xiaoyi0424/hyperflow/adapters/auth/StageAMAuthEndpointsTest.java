package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory;
import io.github.xiaoyi0424.hyperflow.adapters.auth.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AM 端到端：/auth/login、/auth/users（RBAC fail-closed）与管理台页面托管。 */
class StageAMAuthEndpointsTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private static final String USERS = """
            {"users":[
              {"token":"tok-admin","userId":"admin","tenantId":"t1","roles":["admin"],
               "permissions":["data:all","columns:all"],
               "passwordHash":"__HASH__"},
              {"token":"tok-user","userId":"alice","tenantId":"t1","permissions":["data:self"]}
            ]}
            """;

    private Path writeUsers(@TempDir Path dir, String hash) throws Exception {
        Path file = dir.resolve("users.json");
        Files.writeString(file, USERS.replace("__HASH__", hash), StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void authEndpointsAreWiredForFileUserDirectory(@TempDir Path dir) throws Exception {
        Path file = writeUsers(dir, PasswordHasher.hash("admin-pass"));
        try (HyperFlowServer.Running running = HyperFlowServer.start(
                0, new io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore(),
                "test", () -> true, null, null, FileUserDirectory.load(file))) {
            String base = "http://127.0.0.1:" + running.port();

            // 登录：成功 / 失败 / 方法不符
            HttpResponse<String> ok = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"username\":\"admin\",\"password\":\"admin-pass\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode());
            assertTrue(ok.body().contains("\"token\":\"tok-admin\""));
            assertTrue(ok.body().contains("\"userId\":\"admin\""));

            assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"username\":\"admin\",\"password\":\"wrong\"}")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(405, client.send(HttpRequest.newBuilder(URI.create(base + "/auth/login"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());

            // /auth/users：admin 200、无令牌 401、非 admin 403
            HttpResponse<String> admin = client.send(HttpRequest.newBuilder(URI.create(base + "/auth/users"))
                    .header("Authorization", "Bearer tok-admin").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, admin.statusCode());
            assertTrue(admin.body().contains("\"userId\":\"admin\""));
            assertFalse(admin.body().contains("tok-admin"), "摘要不得回显令牌");
            assertFalse(admin.body().contains("pbkdf2-sha256"), "摘要不得回显哈希");

            assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/auth/users"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(403, client.send(HttpRequest.newBuilder(URI.create(base + "/auth/users"))
                    .header("Authorization", "Bearer tok-user").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // 未认证 API 仍 401；登录换得的令牌可用
            assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> api = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("Authorization", "Bearer tok-admin").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, api.statusCode());
        }
    }

    @Test
    void applicationAutoWiresAuthEndpointsAndAdminConsole(@TempDir Path dir) throws Exception {
        Path file = writeUsers(dir, PasswordHasher.hash("admin-pass"));
        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfigJson("""
                        {"name":"Order","version":1,"tenantScoped":true,"dataPermField":"owner_user_id",
                         "fields":[
                           {"name":"id","type":"LONG","primaryKey":true},
                           {"name":"tenant_id","type":"STRING","required":true},
                           {"name":"owner_user_id","type":"STRING","required":true},
                           {"name":"amount","type":"DECIMAL","required":true}
                         ]}
                        """)
                .withTokenVerifier(FileUserDirectory.load(file))
                .withStaticSite("/admin/", Path.of("..", "web-admin"))
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            HttpResponse<String> login = client.send(HttpRequest.newBuilder(URI.create(base + "/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"username\":\"admin\",\"password\":\"admin-pass\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, login.statusCode());
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/auth/users"))
                    .header("Authorization", "Bearer tok-admin").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/admin/rbac.html"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode(),
                    "RBAC 控制台页面应随 /admin/ 托管");
        }
    }
}
