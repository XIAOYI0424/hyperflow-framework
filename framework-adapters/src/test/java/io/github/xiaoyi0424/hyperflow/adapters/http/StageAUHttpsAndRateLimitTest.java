package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AU 验收：内建 HTTPS（PKCS12 自签证书）+ 进程级全局限流（429 与指标）。 */
class StageAUHttpsAndRateLimitTest {

    private static final String KEYSTORE = "src/test/resources/hf-test-keystore.p12";
    private static final String PASSWORD = "hf-test-pass";

    private static ModelDef demoModel() {
        return new ModelDef("Demo", 1, true, null, 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("name", FieldType.STRING)));
    }

    private static HttpClient trustAllClient() throws Exception {
        TrustManager[] trustAll = {new javax.net.ssl.X509ExtendedTrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType, java.net.Socket socket) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType, java.net.Socket socket) {
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType,
                                           javax.net.ssl.SSLEngine engine) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType,
                                           javax.net.ssl.SSLEngine engine) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trustAll, new java.security.SecureRandom());
        return HttpClient.newBuilder().sslContext(ssl).build();
    }

    @Test
    void builtInHttpsServesOverTls() throws Exception {
        SSLContext ssl = TlsContextLoader.load(Path.of(KEYSTORE), PASSWORD);
        assertNotNull(ssl);
        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(demoModel())
                .withTls(Path.of(KEYSTORE), PASSWORD)
                .start(0);
        try {
            HttpResponse<String> res = trustAllClient().send(HttpRequest.newBuilder(
                            URI.create("https://127.0.0.1:" + app.port() + "/health/live"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, res.statusCode());
            assertEquals("{\"status\":\"UP\"}", res.body());
        } finally {
            app.close();
        }
    }

    @Test
    void globalRateLimitReturns429AndReportsMetricWhileHealthStaysExempt() throws Exception {
        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(demoModel())
                .withGlobalRateLimit(new GlobalRateLimiter(0.0001, 1))
                .start(0);
        try {
            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + app.port();
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/openapi.json"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode(), "首个请求消耗桶内令牌");
            HttpResponse<String> limited = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/openapi.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(429, limited.statusCode(), "桶耗尽后返回 429");
            assertEquals("RATE_LIMITED", io.github.xiaoyi0424.hyperflow.control.json.JsonCodec
                    .parseObject(limited.body()).get("error"));

            // 探针与指标豁免全局限流
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/health/live"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> metrics = client.send(HttpRequest.newBuilder(URI.create(base + "/metrics"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("hyperflow_rate_limited_total 1"),
                    "/metrics 暴露被拒绝计数");
        } finally {
            app.close();
        }
    }

    @Test
    void envBasedTlsAndRateLimitResolvers() {
        GlobalRateLimiter limiter = HyperFlowApplication.resolveGlobalRateLimit(
                Map.of("HYPERFLOW_GLOBAL_RATE_LIMIT", "50"));
        assertNotNull(limiter);
        assertTrue(limiter.tryAcquire());
        assertNull(HyperFlowApplication.resolveGlobalRateLimit(Map.of()));
        assertNotNull(HyperFlowApplication.resolveSslContext(null, null,
                Map.of("HYPERFLOW_TLS_KEYSTORE", KEYSTORE, "HYPERFLOW_TLS_KEYSTORE_PASSWORD", PASSWORD)));
        assertNull(HyperFlowApplication.resolveSslContext(null, null, Map.of()));
    }
}
