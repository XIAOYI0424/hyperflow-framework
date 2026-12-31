package io.github.xiaoyi0424.hyperflow.plugins.manager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

/**
 * 阶段 8 · 插件包 SHA-256 摘要校验与签名密钥轮换。
 *
 * <p>按 {@code pluginName@keyId} 管理签名密钥，支持主/备密钥轮换（新旧密钥并行期内
 * 两者均可通过校验）。校验产物字节的 SHA-256，与 {@link PluginDescriptor#sha256()} 比对；
 * 描述符未声明摘要或摘要不匹配时 fail-closed。
 */
public final class PluginSignatureVerifier {
    private final Map<String, String> keys = new HashMap<>();
    private String activeKeyId = "k1";

    public void putKey(String keyId, String secret) {
        keys.put(keyId, secret);
    }

    public void rotateTo(String keyId) {
        if (!keys.containsKey(keyId)) {
            throw new IllegalArgumentException("Unknown signing key: " + keyId);
        }
        activeKeyId = keyId;
    }

    public String activeKeyId() {
        return activeKeyId;
    }

    /** 计算带签名的摘要：SHA-256(产物字节 + 密钥)，密钥轮换期间历史摘要仍可校验。 */
    public String sign(byte[] artifact, String keyId) {
        String secret = keys.get(keyId);
        if (secret == null) {
            throw new IllegalArgumentException("Unknown signing key: " + keyId);
        }
        return sha256(concat(artifact, secret.getBytes(StandardCharsets.UTF_8)));
    }

    public boolean verify(byte[] artifact, PluginDescriptor descriptor) {
        String expected = descriptor.sha256();
        if (expected == null || expected.isBlank()) {
            return false;
        }
        for (String secret : keys.values()) {
            if (constantTimeEquals(expected, sha256(concat(artifact, secret.getBytes(StandardCharsets.UTF_8))))) {
                return true;
            }
        }
        return false;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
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
