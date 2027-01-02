package io.github.xiaoyi0424.hyperflow.adapters.http;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * TLS 上下文装载器（补齐阶段 AU）：从 PKCS12（优先）或 JKS 密钥库构建
 * {@link javax.net.ssl.SSLContext}，供 {@code HttpsServer} 内建 HTTPS。
 * 纯 JDK 实现；生产建议正式 CA 证书，自签证书适用于内网/测试。
 */
public final class TlsContextLoader {

    private TlsContextLoader() {
    }

    /** 从密钥库文件装载 SSLContext；两代格式都不支持时抛出 IllegalArgumentException。 */
    public static javax.net.ssl.SSLContext load(Path keystore, String password) {
        Objects.requireNonNull(keystore, "keystore");
        char[] pass = password == null ? new char[0] : password.toCharArray();
        Exception last = null;
        for (String type : new String[]{"PKCS12", "JKS"}) {
            try (var in = Files.newInputStream(keystore)) {
                java.security.KeyStore ks = java.security.KeyStore.getInstance(type);
                ks.load(in, pass);
                return build(ks, pass);
            } catch (Exception e) {
                last = e;
            }
        }
        throw new IllegalArgumentException("Failed to load TLS keystore: " + keystore, last);
    }

    private static javax.net.ssl.SSLContext build(java.security.KeyStore ks, char[] pass) throws Exception {
        javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory
                .getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pass);
        javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        return context;
    }
}
