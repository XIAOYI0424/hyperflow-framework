package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory;
import io.github.xiaoyi0424.hyperflow.adapters.auth.StaticTokenVerifier;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 AL 验收：HYPERFLOW_USERS_FILE 自动接线优先于单令牌基线（Server 与 Application 同源）。 */
class StageALUserDirectoryWiringTest {

    @Test
    void usersFileEnvWiresMultiUserDirectoryBeforeStaticToken(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("users.json");
        Files.writeString(file, """
                {"users": [
                  {"token": "tok-a", "userId": "alice", "tenantId": "t1", "permissions": ["data:self"]},
                  {"token": "tok-b", "userId": "bob", "tenantId": "t2", "permissions": ["data:self"]}
                ]}""", StandardCharsets.UTF_8);

        TokenVerifier verifier = HyperFlowApplication.resolveTokenVerifier(
                Map.of("HYPERFLOW_USERS_FILE", file.toString(), "HYPERFLOW_API_TOKEN", "legacy"));
        assertInstanceOf(FileUserDirectory.class, verifier, "用户目录优先于单令牌基线");
        assertEquals("alice", verifier.verify("tok-a").orElseThrow().userId());
        assertEquals("bob", verifier.verify("tok-b").orElseThrow().userId());
        assertTrue(verifier.verify("legacy").isEmpty(), "旧单令牌不再生效");
    }

    @Test
    void staticTokenFallbackRemainsWhenNoUsersFile() {
        TokenVerifier verifier = HyperFlowApplication.resolveTokenVerifier(
                Map.of("HYPERFLOW_API_TOKEN", "legacy", "HYPERFLOW_API_USER", "u1", "HYPERFLOW_API_TENANT", "t9"));
        assertInstanceOf(StaticTokenVerifier.class, verifier);
        Identity identity = verifier.verify("legacy").orElseThrow();
        assertEquals("u1", identity.userId());
        assertEquals("t9", identity.tenantId());
        assertNull(HyperFlowApplication.resolveTokenVerifier(Map.of()), "无任何凭据时不启用认证");
    }
}
