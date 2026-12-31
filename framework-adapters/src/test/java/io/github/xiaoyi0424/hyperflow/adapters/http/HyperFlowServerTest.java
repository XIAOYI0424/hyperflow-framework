package io.github.xiaoyi0424.hyperflow.adapters.http;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 B 验收：可启动服务入口 + 文件持久化（重启数据不丢）。 */
class HyperFlowServerTest {

    @Test
    void serverServesCrudOpenApiMetricsAndSurvivesRestart(@TempDir Path dataDir) throws Exception {
        HttpClient client = HttpClient.newHttpClient();

        HyperFlowServer.Running first = HyperFlowServer.start(0, dataDir);
        String base;
        try {
            base = "http://127.0.0.1:" + first.port();
            HttpResponse<String> created = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("Content-Type", "application/json")
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"id\":7,\"owner_user_id\":\"alice\",\"amount\":99,\"internal_note\":\"secret\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, created.statusCode(), "body: " + created.body());
            assertTrue(created.body().contains("******"), "敏感字段出口脱敏");

            HttpResponse<String> openapi = client.send(HttpRequest.newBuilder(URI.create(base + "/openapi.json"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, openapi.statusCode());
            assertTrue(openapi.body().contains("/api/t_order"));

            HttpResponse<String> metrics = client.send(HttpRequest.newBuilder(URI.create(base + "/metrics"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("hyperflow_traffic"));
        } finally {
            first.close();
        }

        // 重启（新进程实例）后数据仍在
        HyperFlowServer.Running second = HyperFlowServer.start(0, dataDir);
        try {
            String base2 = "http://127.0.0.1:" + second.port();
            HttpResponse<String> got = client.send(HttpRequest.newBuilder(URI.create(base2 + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, got.statusCode());
            assertTrue(got.body().contains("\"amount\":99"), "重启后数据不丢失: " + got.body());
            assertTrue(got.body().contains("******"));
        } finally {
            second.close();
        }
    }

    @Test
    void complianceAndTuningEndpointsExposeGovernanceTools(@TempDir Path dataDir) throws Exception {
        HyperFlowServer.Running running = HyperFlowServer.start(0, dataDir);
        try {
            String base = "http://127.0.0.1:" + running.port();
            HttpClient client = HttpClient.newHttpClient();
            client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());

            HttpResponse<String> compliance = client.send(HttpRequest.newBuilder(URI.create(base + "/compliance"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, compliance.statusCode());
            assertTrue(compliance.body().contains("\"compliant\":true"), compliance.body());
            assertTrue(compliance.body().contains("secretScanClean"));

            HttpResponse<String> tuning = client.send(HttpRequest.newBuilder(URI.create(base + "/tuning"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tuning.statusCode());
            assertTrue(tuning.body().contains("\"action\""), tuning.body());
            assertTrue(tuning.body().contains("\"predictedQps\""), tuning.body());
        } finally {
            running.close();
        }
    }
}
