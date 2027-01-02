package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 AT 验收：用户管控 API（增/删/改密）、登录失败限流（429）、
 * 登录审计（admin-only，不含口令）与 fail-closed 鉴权。
 */
class StageATIdentityOpsTest {

    private static final String ADMIN_TOKEN = "tok-admin";

    private static Path usersFile(Path dir, String adminPassword) throws Exception {
        Path file = dir.resolve("users.json");
        String json = JsonCodec.write(Map.of("users", List.of(Map.of(
                "token", ADMIN_TOKEN,
                "userId", "admin",
                "tenantId", "t1",
                "roles", List.of("admin"),
                "permissions", List.of("data:all", "columns:all"),
                "passwordHash", PasswordHasher.hash(adminPassword)))));
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void fileDirectoryManagementCreateRemoveResetPassword(@TempDir Path dir) throws Exception {
        Path file = usersFile(dir, "admin-pass-1");
        FileUserDirectory directory = FileUserDirectory.load(file);
        assertEquals(1, directory.userCount());

        String token = directory.createUser("alice", "t2", Set.of("teacher"),
                Set.of("data:self"), "alice-pass-1");
        assertTrue(token.startsWith("hf-"));
        assertEquals(2, directory.userCount());
        assertEquals("alice", directory.authenticate("alice", "alice-pass-1").orElseThrow().userId());
        assertEquals("t2", directory.verify(token).orElseThrow().tenantId());
        assertTrue(directory.userSummaries().stream()
                .noneMatch(s -> String.valueOf(s).contains(token) || String.valueOf(s).contains("alice-pass-1")),
                "摘要不回显令牌与口令哈希");

        directory.resetPassword("alice", "alice-pass-2");
        assertTrue(directory.authenticate("alice", "alice-pass-1").isEmpty());
        assertEquals("alice", directory.authenticate("alice", "alice-pass-2").orElseThrow().userId());
        assertEquals(token, directory.tokenOf("alice").orElseThrow(), "改密不改变令牌");

        directory.removeUser("alice");
        assertEquals(1, directory.userCount());
        assertTrue(directory.verify(token).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> directory.removeUser("admin"),
                "最后一个用户不可删除");

        FileUserDirectory memory = FileUserDirectory.of(Map.of("t", new io.github.xiaoyi0424.hyperflow.spi.auth.Identity(
                "u", "t", Set.of(), Set.of())));
        assertThrows(UnsupportedOperationException.class,
                () -> memory.createUser("x", "t", Set.of(), Set.of(), "pass123"));
    }

    @Test
    void loginRateLimitAuditAndUserAdminEndpoints(@TempDir Path dir) throws Exception {
        Path file = usersFile(dir, "admin-pass-1");
        FileUserDirectory directory = FileUserDirectory.load(file);
        HyperFlowServer.Running app = HyperFlowServer.start(0, new InMemoryRecordStore(), "mem",
                () -> true, null, null, directory);
        try {
            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + app.port();

            // 登录失败 5 次后被窗口限流（429）
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> bad = post(client, base + "/auth/login",
                        "{\"username\":\"admin\",\"password\":\"wrong\"}", null);
                assertEquals(401, bad.statusCode());
            }
            HttpResponse<String> locked = post(client, base + "/auth/login",
                    "{\"username\":\"admin\",\"password\":\"wrong\"}", null);
            assertEquals(429, locked.statusCode(), "超过失败窗口阈值触发 429");
            assertTrue(JsonCodec.parseObject(locked.body()).containsKey("retryAfterMs"));

            // 审计（admin-only，不含口令）
            HttpResponse<String> noAuth = client.send(HttpRequest.newBuilder(URI.create(base + "/auth/audit"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, noAuth.statusCode());
            HttpResponse<String> audit = client.send(HttpRequest.newBuilder(URI.create(base + "/auth/audit"))
                    .header("Authorization", "Bearer " + ADMIN_TOKEN).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, audit.statusCode());
            assertTrue(audit.body().contains("RATE_LIMITED"));
            assertFalse(audit.body().contains("admin-pass-1"), "审计绝不回显口令");

            // 创建用户（admin-only）→ 一次性令牌可登录
            HttpResponse<String> created = post(client, base + "/auth/users",
                    "{\"userId\":\"alice\",\"tenantId\":\"t2\",\"roles\":[\"teacher\"],"
                            + "\"permissions\":[\"data:self\"],\"password\":\"alice-pass-1\"}",
                    ADMIN_TOKEN);
            assertEquals(201, created.statusCode(), created.body());
            String aliceToken = String.valueOf(JsonCodec.parseObject(created.body()).get("token"));
            assertTrue(aliceToken.startsWith("hf-"));

            HttpResponse<String> login = post(client, base + "/auth/login",
                    "{\"username\":\"alice\",\"password\":\"alice-pass-1\"}", null);
            assertEquals(200, login.statusCode());
            assertEquals(aliceToken, JsonCodec.parseObject(login.body()).get("token"));

            // 非 admin 用户访问管控接口 → 403
            HttpResponse<String> forbidden = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/auth/users"))
                    .header("Authorization", "Bearer " + aliceToken).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, forbidden.statusCode());

            // 改密 → 旧口令失效、新口令生效
            HttpResponse<String> reset = post(client, base + "/auth/users/alice/password",
                    "{\"newPassword\":\"alice-pass-2\"}", ADMIN_TOKEN);
            assertEquals(200, reset.statusCode());
            assertEquals(401, post(client, base + "/auth/login",
                    "{\"username\":\"alice\",\"password\":\"alice-pass-1\"}", null).statusCode());
            assertEquals(200, post(client, base + "/auth/login",
                    "{\"username\":\"alice\",\"password\":\"alice-pass-2\"}", null).statusCode());

            // 删除用户 → 令牌立即失效
            HttpResponse<String> delete = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/auth/users/alice"))
                    .header("Authorization", "Bearer " + ADMIN_TOKEN)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, delete.statusCode());
            assertTrue(directory.tokenOf("alice").isEmpty());
        } finally {
            app.close();
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
