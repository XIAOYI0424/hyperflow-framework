package io.github.xiaoyi0424.hyperflow.spi.auth;

import java.util.Optional;

/** 令牌校验端口：JWT/OAuth2 适配器实现，业务不感知令牌格式。 */
@FunctionalInterface
public interface TokenVerifier {
    Optional<Identity> verify(String token);
}
