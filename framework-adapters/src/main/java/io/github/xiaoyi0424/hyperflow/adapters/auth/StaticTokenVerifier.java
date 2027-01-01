package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Set;

/**
 * 静态令牌校验器：校验请求令牌与配置值一致（常量时间比较），一致则返回固定身份。
 * 适用于测试环境或小规模部署的安全基线；生产建议接入统一认证（JWT/OAuth2 JWKS 等）。
 */
public final class StaticTokenVerifier implements TokenVerifier {
    private final String expectedToken;
    private final Identity identity;

    public StaticTokenVerifier(String expectedToken, String userId, String tenantId, Set<String> roles) {
        if (expectedToken == null || expectedToken.isBlank()) {
            throw new IllegalArgumentException("expectedToken must not be blank");
        }
        this.expectedToken = expectedToken;
        this.identity = new Identity(
                userId == null || userId.isBlank() ? "api-user" : userId,
                tenantId == null || tenantId.isBlank() ? "default" : tenantId,
                roles == null ? Set.of() : roles,
                Set.of());
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        boolean match = MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
        return match ? Optional.of(identity) : Optional.empty();
    }
}
