package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StaticTokenVerifierTest {

    @Test
    void verifiesStaticTokenAndReturnsIdentity() {
        StaticTokenVerifier verifier = new StaticTokenVerifier("secret-123", "alice", "t1", Set.of("admin"));
        Optional<Identity> ok = verifier.verify("secret-123");
        assertTrue(ok.isPresent());
        assertEquals("alice", ok.get().userId());
        assertEquals("t1", ok.get().tenantId());
        assertTrue(ok.get().roles().contains("admin"));

        assertTrue(verifier.verify("wrong").isEmpty());
        assertTrue(verifier.verify(null).isEmpty());
        assertTrue(verifier.verify(" ").isEmpty());

        StaticTokenVerifier defaults = new StaticTokenVerifier("tk", null, null, null);
        Identity identity = defaults.verify("tk").orElseThrow();
        assertEquals("api-user", identity.userId());
        assertEquals("default", identity.tenantId());
        assertTrue(identity.roles().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> new StaticTokenVerifier(" ", "a", "b", null));
    }
}
