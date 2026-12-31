package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 补齐阶段 E · 纯 JDK RS256 JWT 校验器（OAuth2/JWKS 兼容）：从 JWKS JSON 解析 RSA 公钥，
 * 校验头部 alg/kid、签名与过期时间，并提取主体/租户/角色/权限。
 */
public final class JwksTokenVerifier implements TokenVerifier {
    private final Map<String, PublicKey> keys = new LinkedHashMap<>();
    private final long clockSkewSeconds;

    public JwksTokenVerifier(String jwksJson) {
        this(jwksJson, 0);
    }

    public JwksTokenVerifier(String jwksJson, long clockSkewSeconds) {
        this.clockSkewSeconds = Math.max(0, clockSkewSeconds);
        Map<String, Object> jwks = JsonCodec.parseObject(jwksJson);
        Object keysObj = jwks.get("keys");
        if (!(keysObj instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("JWKS requires non-empty keys");
        }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> k) || !"RSA".equals(k.get("kty"))) {
                continue;
            }
            String kid = k.get("kid") == null ? "default" : String.valueOf(k.get("kid"));
            String n = String.valueOf(k.get("n"));
            String e = String.valueOf(k.get("e"));
            if (n.isEmpty() || e.isEmpty() || "null".equals(n) || "null".equals(e)) {
                continue;
            }
            try {
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(n));
                BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(e));
                PublicKey key = KeyFactory.getInstance("RSA")
                        .generatePublic(new RSAPublicKeySpec(modulus, exponent));
                keys.put(kid, key);
            } catch (Exception ex) {
                throw new IllegalArgumentException("Invalid JWK: " + kid, ex);
            }
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("JWKS contains no usable RSA key");
        }
    }

    public Set<String> keyIds() {
        return Collections.unmodifiableSet(keys.keySet());
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            Map<String, Object> header = JsonCodec.parseObject(
                    new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8));
            if (!"RS256".equals(header.get("alg"))) {
                return Optional.empty();
            }
            String kid = header.get("kid") == null ? "default" : String.valueOf(header.get("kid"));
            PublicKey key = keys.get(kid);
            if (key == null) {
                return Optional.empty();
            }
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
            byte[] sigBytes = Base64.getUrlDecoder().decode(parts[2]);
            if (!signature.verify(sigBytes)) {
                return Optional.empty();
            }
            Map<String, Object> payload = JsonCodec.parseObject(
                    new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
            Object expObj = payload.get("exp");
            if (!(expObj instanceof Number exp)) {
                return Optional.empty();
            }
            long now = System.currentTimeMillis() / 1000L;
            if (exp.longValue() + clockSkewSeconds < now) {
                return Optional.empty();
            }
            return Optional.of(new Identity(
                    stringValue(payload.get("sub")),
                    stringValue(payload.get("tenant")),
                    splitSet(payload.get("roles")),
                    splitSet(payload.get("perms"))));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static Set<String> splitSet(Object value) {
        if (value instanceof List<?> list) {
            Set<String> out = new java.util.LinkedHashSet<>();
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        if (value instanceof String s && !s.isBlank()) {
            return Set.of(s.split(","));
        }
        return Set.of();
    }
}
