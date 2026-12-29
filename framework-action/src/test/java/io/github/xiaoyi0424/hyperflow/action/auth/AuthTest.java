package io.github.xiaoyi0424.hyperflow.action.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AuthTest {

    @Test
    void jwtRoundTripAndTamperRejection() {
        JwtTokenService jwt = new JwtTokenService("super-secret", 3600);
        Identity identity = new Identity("u1", "t1", Set.of("admin"), Set.of("order.write"));
        String token = jwt.issue(identity);

        Identity parsed = jwt.verify(token).orElseThrow();
        assertEquals("u1", parsed.userId());
        assertEquals("t1", parsed.tenantId());
        assertTrue(parsed.roles().contains("admin"));
        assertTrue(parsed.permissions().contains("order.write"));

        assertEquals(String.valueOf(token.charAt(0)), String.valueOf(token.charAt(0)));
        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertTrue(jwt.verify(tampered).isEmpty(), "篡改签名应校验失败");
        assertTrue(jwt.verify("not.a.jwt").isEmpty());
    }

    @Test
    void expiredTokenRejected() {
        JwtTokenService jwt = new JwtTokenService("s", -1);
        assertTrue(jwt.verify(jwt.issue(new Identity("u", "t", Set.of(), Set.of()))).isEmpty());
    }

    @Test
    void rbacChecksRoleAndDirectPermissions() {
        RbacAuthorizer rbac = new RbacAuthorizer();
        rbac.grant("admin", "order.write", "order.read");
        Identity admin = new Identity("u1", "t1", Set.of("admin"), Set.of());
        Identity guest = new Identity("u2", "t1", Set.of("guest"), Set.of("order.read"));
        assertTrue(rbac.hasPermission(admin, "order.write"));
        assertTrue(rbac.hasPermission(guest, "order.read"));
        assertFalse(rbac.hasPermission(guest, "order.write"));
        assertFalse(rbac.hasPermission(null, "order.read"));
    }
}
