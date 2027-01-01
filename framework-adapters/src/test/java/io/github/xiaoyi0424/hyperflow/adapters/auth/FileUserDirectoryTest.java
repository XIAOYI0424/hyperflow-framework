package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 AL 验收：文件多用户身份目录——多令牌多租户、fail-closed、常量时间比较。 */
class FileUserDirectoryTest {

    private static final String USERS_JSON = """
            {
              "users": [
                {"token": "tok-alice", "userId": "alice", "tenantId": "t1",
                 "roles": ["admin"], "permissions": ["data:self", "columns:all"]},
                {"token": "tok-bob", "userId": "bob", "tenantId": "t2",
                 "permissions": ["data:self"]}
              ]
            }""";

    @Test
    void loadsUsersAndVerifiesTokenToIdentityBinding(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("users.json");
        Files.writeString(file, USERS_JSON, StandardCharsets.UTF_8);
        FileUserDirectory directory = FileUserDirectory.load(file);
        assertEquals(2, directory.userCount());

        Identity alice = directory.verify("tok-alice").orElseThrow();
        assertEquals("alice", alice.userId());
        assertEquals("t1", alice.tenantId());
        assertEquals(Set.of("admin"), alice.roles());
        assertEquals(Set.of("data:self", "columns:all"), alice.permissions());

        Identity bob = directory.verify("tok-bob").orElseThrow();
        assertEquals("bob", bob.userId());
        assertEquals("t2", bob.tenantId());
        assertTrue(bob.roles().isEmpty());

        assertTrue(directory.verify("tok-unknown").isEmpty(), "未知令牌 fail-closed");
        assertTrue(directory.verify(null).isEmpty());
        assertTrue(directory.verify("  ").isEmpty());
    }

    @Test
    void rejectsMissingFileAndMalformedEntries(@TempDir Path dir) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> FileUserDirectory.load(dir.resolve("missing.json")));
        Path empty = dir.resolve("empty.json");
        Files.writeString(empty, "{\"users\": []}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> FileUserDirectory.load(empty));
        Path missingField = dir.resolve("bad.json");
        Files.writeString(missingField, "{\"users\": [{\"token\": \"t\", \"userId\": \"u\"}]}",
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> FileUserDirectory.load(missingField));
    }

    @Test
    void ofBuilderRequiresAtLeastOneUser() {
        FileUserDirectory directory = FileUserDirectory.of(Map.of(
                "tok-x", new Identity("u", "t", Set.of(), Set.of("data:self"))));
        assertTrue(directory.verify("tok-x").isPresent());
        assertTrue(directory.verify("tok-x").orElseThrow().permissions().contains("data:self"));
        assertThrows(IllegalArgumentException.class, () -> FileUserDirectory.of(Map.of()));
    }
}
