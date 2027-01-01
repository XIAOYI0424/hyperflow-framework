package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 测试页托管验收：静态目录（/demo/）与可选 CORS 预检/响应头。
 */
class StageWWebDemoTest {

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void staticDemoSiteServedAndTraversalBlocked(@TempDir Path tmp) throws Exception {
        Path demo = tmp.resolve("demo");
        Files.createDirectories(demo.resolve("assets"));
        Files.writeString(demo.resolve("index.html"),
                "<html><body>hyperflow-demo-page</body></html>", StandardCharsets.UTF_8);
        Files.writeString(demo.resolve("assets").resolve("app.js"),
                "console.log('demo');", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("secret.txt"), "TOP-SECRET", StandardCharsets.UTF_8);

        try (HyperFlowServer.Running running = HyperFlowServer.start(
                0, new InMemoryRecordStore(), "test", () -> true, demo, null)) {
            String base = "http://127.0.0.1:" + running.port();

            HttpResponse<String> index = client.send(HttpRequest.newBuilder(URI.create(base + "/demo/"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, index.statusCode());
            assertTrue(index.body().contains("hyperflow-demo-page"));
            assertTrue(index.headers().firstValue("Content-Type").orElse("").contains("text/html"));

            HttpResponse<String> js = client.send(HttpRequest.newBuilder(URI.create(base + "/demo/assets/app.js"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, js.statusCode());
            assertTrue(js.body().contains("console.log"));
            assertTrue(js.headers().firstValue("Content-Type").orElse("").contains("javascript"));

            HttpResponse<String> missing = client.send(HttpRequest.newBuilder(URI.create(base + "/demo/nope.html"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missing.statusCode());

            HttpResponse<String> traversal = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/demo/%2e%2e/secret.txt"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertNotEquals(200, traversal.statusCode(), "目录穿越必须被拒绝");
            assertFalse(traversal.body().contains("TOP-SECRET"));
        }
    }

    @Test
    void corsPreflightAndHeadersOnApiResponses() throws Exception {
        try (HyperFlowServer.Running running = HyperFlowServer.start(
                0, new InMemoryRecordStore(), "test", () -> true, null, "*")) {
            String base = "http://127.0.0.1:" + running.port();

            HttpResponse<String> preflight = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("Origin", "http://localhost:5173")
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "content-type,x-tenant-id")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, preflight.statusCode());
            assertEquals("*", preflight.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertTrue(preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("")
                    .contains("X-Tenant-Id"));

            HttpResponse<String> post = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("Content-Type", "application/json")
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"id\":1,\"owner_user_id\":\"alice\",\"amount\":10}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, post.statusCode());
            assertEquals("*", post.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        }
    }
}
