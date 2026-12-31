package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.action.auth.JwtTokenService;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 O 验收：认证门面统一 + JSON BigDecimal 精确往返。 */
class StageOUnifiedAuthTest {

    @Test
    void unifiedVerifierRoutesByAlgorithm() throws Exception {
        // HS256
        JwtTokenService hs256Service = new JwtTokenService("secret", 3600);
        Identity hs256Identity = new io.github.xiaoyi0424.hyperflow.spi.auth.Identity(
                "hs-user", "t1", java.util.Set.of("buyer"), java.util.Set.of());
        String hs256Token = hs256Service.issue(hs256Identity);

        // RS256
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) pair.getPublic();
        RSAPrivateKey priv = (RSAPrivateKey) pair.getPrivate();
        String jwks = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k1\",\"n\":\""
                + b64(pub.getModulus()) + "\",\"e\":\"" + b64(pub.getPublicExponent()) + "\"}]}";
        JwksTokenVerifier rs256Verifier = new JwksTokenVerifier(jwks);
        String rs256Token = signRs256(priv, "k1",
                "{\"sub\":\"rs-user\",\"tenant\":\"t1\",\"roles\":\"admin\",\"exp\":"
                        + (System.currentTimeMillis() / 1000 + 3600) + "}");

        // 门面：按算法自动路由
        UnifiedTokenVerifier unified = new UnifiedTokenVerifier(hs256Service, rs256Verifier);
        assertEquals("hs-user", unified.verify(hs256Token).orElseThrow().userId());
        assertEquals("rs-user", unified.verify(rs256Token).orElseThrow().userId());

        // 篡改任一算法的 token 均拒绝
        assertTrue(unified.verify(hs256Token.substring(0, hs256Token.length() - 2) + "xx").isEmpty());
        assertTrue(unified.verify(rs256Token.substring(0, rs256Token.length() - 2) + "xx").isEmpty());
    }

    @Test
    void jsonCodecBigDecimalRoundTrip() {
        String json = "{\"price\":99.99,\"count\":3}";
        Map<String, Object> parsed = JsonCodec.parseObject(json);
        assertEquals(new BigDecimal("99.99"), parsed.get("price"));
        assertEquals(3L, parsed.get("count"));

        Map<String, Object> source = Map.of("price", new BigDecimal("123.45"));
        String written = JsonCodec.write(source);
        assertTrue(written.contains("123.45"));
        Map<String, Object> reparsed = JsonCodec.parseObject(written);
        assertEquals(new BigDecimal("123.45"), reparsed.get("price"));
    }

    private static String b64(java.math.BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String signRs256(RSAPrivateKey key, String kid, String payloadJson) throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + kid + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                payloadJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update((header + "." + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return header + "." + payload + "." + signature;
    }
}
