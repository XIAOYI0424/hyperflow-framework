package io.github.xiaoyi0424.hyperflow.plugins.mcp.transport;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.util.Objects;
import java.util.Optional;

/**
 * Bearer Token 身份解析器：把 HTTP Authorization 头交由宿主 TokenVerifier 校验，
 * 校验失败一律返回空，由传输层 fail-closed 拒绝。
 */
public final class BearerTokenIdentityResolver {
    private static final String PREFIX = "Bearer ";

    private final TokenVerifier verifier;

    public BearerTokenIdentityResolver(TokenVerifier verifier) {
        this.verifier = Objects.requireNonNull(verifier, "verifier");
    }

    public Optional<Identity> resolve(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String token = authorizationHeader.substring(PREFIX.length()).trim();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        return verifier.verify(token);
    }
}
