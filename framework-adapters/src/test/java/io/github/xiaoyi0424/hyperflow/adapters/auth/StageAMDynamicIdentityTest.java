package io.github.xiaoyi0424.hyperflow.adapters.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AM：PBKDF2 口令哈希、口令登录、用户文件热更新与 RBAC 摘要。 */
class StageAMDynamicIdentityTest {

    private static String usersJson(String token, String hash) {
        return """
                {"users":[
                  {"token":"%s","userId":"alice","tenantId":"t1",
                   "roles":["admin"],"permissions":["data:self","columns:all"]%s},
                  {"token":"tok-guest","userId":"guest","tenantId":"t1","permissions":["data:self"]}
                ]}
                """.formatted(token, hash == null ? "" : ",\"passwordHash\":\"" + hash + "\"");
    }

    @Test
    void pbkdf2HashAndVerify() {
        String encoded = PasswordHasher.hash("s3cret!");
        assertTrue(encoded.startsWith(PasswordHasher.PREFIX + ":"));
        assertTrue(PasswordHasher.verify("s3cret!", encoded));
        assertFalse(PasswordHasher.verify("wrong", encoded));
        assertFalse(PasswordHasher.verify(null, encoded));
        assertFalse(PasswordHasher.verify("s3cret!", null));
        assertFalse(PasswordHasher.verify("s3cret!", "not-a-hash"));
        assertEquals(120_000, PasswordHasher.iterationsOf(encoded).orElseThrow());
        assertTrue(PasswordHasher.iterationsOf("junk").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> PasswordHasher.hash(" "));
    }

    @Test
    void passwordLoginAndHotReload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("users.json");
        String hash = PasswordHasher.hash("alice-pass");
        Files.writeString(file, usersJson("tok-alice", hash), StandardCharsets.UTF_8);
        FileUserDirectory directory = FileUserDirectory.load(file);

        // 口令登录：成功 / 失败 / 无哈希用户拒绝
        Optional<String> login = directory.authenticate("alice", "alice-pass")
                .flatMap(i -> directory.tokenOf("alice"));
        assertTrue(login.isPresent());
        assertEquals("tok-alice", login.get());
        assertTrue(directory.authenticate("alice", "wrong").isEmpty());
        assertTrue(directory.authenticate("guest", "whatever").isEmpty());
        assertTrue(directory.authenticate("nobody", "x").isEmpty());

        // 热更新：改文件（显式推进 mtime）后新用户与令牌即刻生效，无需重启
        Files.writeString(file, usersJson("tok-alice-v2", hash), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(
                Files.getLastModifiedTime(file).toMillis() + 2000));
        assertTrue(directory.verify("tok-alice-v2").isPresent(), "新令牌应热更新生效");
        assertTrue(directory.verify("tok-alice").isEmpty(), "旧令牌应随热更新失效");
        assertTrue(directory.authenticate("alice", "alice-pass").isPresent());

        // RBAC 摘要：不含令牌与口令哈希
        List<Map<String, Object>> summaries = directory.userSummaries();
        assertEquals(2, summaries.size());
        Map<String, Object> alice = summaries.stream()
                .filter(u -> "alice".equals(u.get("userId"))).findFirst().orElseThrow();
        assertTrue((Boolean) alice.get("passwordLogin"));
        assertEquals("t1", alice.get("tenantId"));
        assertFalse(summaries.toString().contains(hash), "摘要不得回显口令哈希");
        assertFalse(summaries.toString().contains("tok-alice"), "摘要不得回显令牌");
    }
}
