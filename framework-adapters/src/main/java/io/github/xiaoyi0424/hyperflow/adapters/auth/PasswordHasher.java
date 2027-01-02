package io.github.xiaoyi0424.hyperflow.adapters.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 口令哈希（纯 JDK PBKDF2WithHmacSHA256）：用于多用户目录的密码登录。
 *
 * <p>编码格式：{@code pbkdf2-sha256:<iterations>:<saltB64>:<hashB64>}；
 * 校验使用常量时间比较；默认迭代 120_000、盐 16 字节、派生密钥 256 位。
 */
public final class PasswordHasher {

    /** 编码前缀，同时充当格式版本号。 */
    public static final String PREFIX = "pbkdf2-sha256";
    private static final int DEFAULT_ITERATIONS = 120_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    /** 生成口令哈希编码（随机盐）。 */
    public static String hash(String password) {
        return hash(password, DEFAULT_ITERATIONS, randomSalt());
    }

    /** 以指定迭代与盐生成（测试与迁移用）。 */
    public static String hash(String password, int iterations, byte[] salt) {
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("password must not be blank");
        }
        if (iterations < 1_000) {
            throw new IllegalArgumentException("iterations must be >= 1000");
        }
        byte[] derived = derive(password.toCharArray(), salt, iterations);
        return PREFIX + ":" + iterations + ":"
                + Base64.getEncoder().encodeToString(salt) + ":"
                + Base64.getEncoder().encodeToString(derived);
    }

    /** 校验口令与编码是否匹配；格式非法视为不匹配（fail-closed）。 */
    public static boolean verify(String password, String encoded) {
        if (password == null || password.isBlank() || encoded == null) {
            return false;
        }
        String[] parts = encoded.split(":");
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = derive(password.toCharArray(), salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 解析编码中的用户名无关元数据（迭代数），供控制台展示强度。 */
    public static Optional<Integer> iterationsOf(String encoded) {
        if (encoded == null) {
            return Optional.empty();
        }
        String[] parts = encoded.split(":");
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            return Optional.of(Integer.parseInt(parts[1]));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        }
    }

    private static byte[] randomSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return salt;
    }
}
