package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StageEJsonAndJwksTest {

    @Test
    void jsonCodecParsesNestedArraysEscapesAndRoundTrips() {
        String json = "{\"a\":1,\"b\":[true,null,\"x\\ny\",2.5],\"c\":{\"d\":\"quote \\\" and slash \\\\\"},\"n\":-12}";
        Map<String, Object> parsed = JsonCodec.parseObject(json);
        assertEquals(1L, parsed.get("a"));
        List<?> b = (List<?>) parsed.get("b");
        assertEquals(4, b.size());
        assertEquals(Boolean.TRUE, b.get(0));
        assertNull(b.get(1));
        assertEquals("x\ny", b.get(2));
        assertEquals(new BigDecimal("2.5"), b.get(3));
        assertEquals("quote \" and slash \\", ((Map<?, ?>) parsed.get("c")).get("d"));
        assertEquals(-12L, parsed.get("n"));

        String written = JsonCodec.write(parsed);
        assertEquals("x\ny", ((List<?>) JsonCodec.parseObject(written).get("b")).get(2));
        assertThrows(IllegalArgumentException.class, () -> JsonCodec.parse("{bad"));
        assertThrows(IllegalArgumentException.class, () -> JsonCodec.parse("[1,]"));
    }

    @Test
    void jwksVerifierAcceptsValidRs256TokenAndRejectsTampering() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) pair.getPublic();
        RSAPrivateKey priv = (RSAPrivateKey) pair.getPrivate();
        String jwks = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k1\",\"use\":\"sig\",\"n\":\""
                + b64Unsigned(pub.getModulus()) + "\",\"e\":\"" + b64Unsigned(pub.getPublicExponent()) + "\"}]}";
        JwksTokenVerifier verifier = new JwksTokenVerifier(jwks);
        assertEquals(Set.of("k1"), verifier.keyIds());

        String token = signRs256(priv, "k1", "{\"sub\":\"alice\",\"tenant\":\"t1\",\"roles\":[\"buyer\"],"
                + "\"perms\":[\"order.read\"],\"exp\":" + (System.currentTimeMillis() / 1000 + 3600) + "}");
        Identity identity = verifier.verify(token).orElseThrow();
        assertEquals("alice", identity.userId());
        assertEquals("t1", identity.tenantId());
        assertTrue(identity.roles().contains("buyer"));
        assertTrue(identity.permissions().contains("order.read"));

        // 篡改 payload 应签名校验失败
        String[] parts = token.split("\\.");
        String tamperedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"sub\":\"root\",\"tenant\":\"t1\",\"exp\":9999999999}".getBytes(StandardCharsets.UTF_8));
        assertTrue(verifier.verify(parts[0] + "." + tamperedPayload + "." + parts[2]).isEmpty());

        // 过期与未知 kid
        assertTrue(verifier.verify(signRs256(priv, "k1", "{\"sub\":\"a\",\"tenant\":\"t\",\"exp\":1}")).isEmpty());
        assertTrue(verifier.verify(signRs256(priv, "k2", "{\"sub\":\"a\",\"tenant\":\"t\",\"exp\":"
                + (System.currentTimeMillis() / 1000 + 3600) + "}")).isEmpty());

        // Bearer 前缀兼容
        assertEquals("alice", new HeaderTokenVerifier(verifier).verify("Bearer " + token)
                .orElseThrow().userId());
        assertThrows(IllegalArgumentException.class, () -> new JwksTokenVerifier("{\"keys\":[]}"));
    }

    private static String b64Unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String signRs256(RSAPrivateKey key, String kid, String payloadJson) throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + kid + "\"}").getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                payloadJson.getBytes(StandardCharsets.UTF_8));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update((header + "." + payload).getBytes(StandardCharsets.UTF_8));
        String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return header + "." + payload + "." + signature;
    }
}
