package io.github.xiaoyi0424.hyperflow.action.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;

/**
 * 纯 JDK 实现的 JWT（HMAC-SHA256）签发与校验，零第三方依赖。
 * 生产可替换为 OAuth2/JWKS 适配器，TokenVerifier 契约不变。
 */
public final class JwtTokenService implements TokenVerifier {
    private final byte[] secret;
    private final long ttlSeconds;

    public JwtTokenService(String secret, long ttlSeconds) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = ttlSeconds;
    }

    public String issue(Identity identity) {
        long exp = System.currentTimeMillis() / 1000 + ttlSeconds;
        String header = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
        String payload = b64("{\"sub\":\"" + esc(identity.userId()) + "\","
                + "\"tenant\":\"" + esc(identity.tenantId()) + "\","
                + "\"roles\":\"" + esc(String.join(",", identity.roles())) + "\","
                + "\"perms\":\"" + esc(String.join(",", identity.permissions())) + "\","
                + "\"exp\":" + exp + "}");
        String signingInput = header + "." + payload;
        return signingInput + "." + b64(hmac(signingInput));
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            String expected = b64(hmac(parts[0] + "." + parts[1]));
            if (!MessageDigestHelper.constantTimeEquals(expected, parts[2])) {
                return Optional.empty();
            }
            String json = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            long exp = Long.parseLong(field(json, "exp"));
            if (exp < System.currentTimeMillis() / 1000) {
                return Optional.empty();
            }
            String userId = field(json, "sub");
            String tenant = field(json, "tenant");
            Set<String> roles = split(field(json, "roles"));
            Set<String> perms = split(field(json, "perms"));
            return Optional.of(new Identity(userId, tenant, roles, perms));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private byte[] hmac(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC init failed", e);
        }
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String field(String json, String key) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        if (idx < 0) {
            return "";
        }
        int start = idx + marker.length();
        if (start < json.length() && json.charAt(start) == '"') {
            int end = json.indexOf('"', start + 1);
            return end < 0 ? "" : json.substring(start + 1, end).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        return json.substring(start, end);
    }

    private static Set<String> split(String s) {
        if (s == null || s.isEmpty()) {
            return Set.of();
        }
        return Set.of(s.split(","));
    }

    private static final class MessageDigestHelper {
        static boolean constantTimeEquals(String a, String b) {
            if (a.length() != b.length()) {
                return false;
            }
            int diff = 0;
            for (int i = 0; i < a.length(); i++) {
                diff |= a.charAt(i) ^ b.charAt(i);
            }
            return diff == 0;
        }
    }
}
