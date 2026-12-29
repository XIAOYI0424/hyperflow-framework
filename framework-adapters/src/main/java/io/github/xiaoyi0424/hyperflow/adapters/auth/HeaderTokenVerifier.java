package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.util.Optional;

/** 认证适配器：从委托 TokenVerifier 解析身份，供 HTTP 层组装 BizContext。 */
public final class HeaderTokenVerifier implements TokenVerifier {
    private final TokenVerifier delegate;

    public HeaderTokenVerifier(TokenVerifier delegate) {
        this.delegate = delegate;
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String raw = token.startsWith("Bearer ") ? token.substring(7) : token;
        return delegate.verify(raw);
    }
}
