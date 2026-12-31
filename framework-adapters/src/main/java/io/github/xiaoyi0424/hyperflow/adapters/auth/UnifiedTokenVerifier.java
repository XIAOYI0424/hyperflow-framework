package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.util.Optional;

/**
 * 补齐阶段 O · 统一认证门面：按 JWT 头部 alg 字段自动选择 HS256 或 RS256 校验器，
 * 业务代码只需依赖此门面，无需感知底层是共享密钥还是非对称密钥。
 */
public final class UnifiedTokenVerifier implements TokenVerifier {
    private final TokenVerifier hs256;
    private final TokenVerifier rs256;

    public UnifiedTokenVerifier(TokenVerifier hs256, TokenVerifier rs256) {
        this.hs256 = hs256;
        this.rs256 = rs256;
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String alg = extractAlg(token);
        if ("RS256".equals(alg)) {
            return rs256.verify(token);
        }
        return hs256.verify(token);
    }

    static String extractAlg(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                return "";
            }
            String headerJson = new String(java.util.Base64.getUrlDecoder()
                    .decode(parts[0]), java.nio.charset.StandardCharsets.UTF_8);
            Object alg = JsonCodec.parseObject(headerJson).get("alg");
            return alg == null ? "" : String.valueOf(alg);
        } catch (RuntimeException e) {
            return "";
        }
    }
}
