package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 B 验收：可启动服务入口 + 文件持久化（重启数据不丢）。 */
class HyperFlowServerTest {

    @Test
    void serverServesCrudOpenApiMetricsAndSurvivesRestart(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dataDir) throws Exception {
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
    void complianceAndTuningEndpointsExposeGovernanceTools(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dataDir) throws Exception {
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

    @Test
    void analysisAndKnowledgeEndpointsExposeInspectorAdrKnowledgeQueryPlan(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dataDir) throws Exception {
        HyperFlowServer.Running running = HyperFlowServer.start(0, dataDir);
        try {
            String base = "http://127.0.0.1:" + running.port();
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> archAudit = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/audit/architecture"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, archAudit.statusCode());
            assertTrue(archAudit.body().contains("\"passed\":true"), archAudit.body());

            HttpResponse<String> adr = client.send(HttpRequest.newBuilder(URI.create(base + "/adr"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, adr.statusCode());
            assertTrue(adr.body().contains("Domain 零第三方依赖"));
            assertTrue(adr.body().contains("ACCEPTED"));

            HttpResponse<String> knowledge = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/knowledge?q=redis"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, knowledge.statusCode());
            assertTrue(knowledge.body().contains("Redis 宕机"));
            assertFalse(knowledge.body().contains("MQ 不可用"), "关键字检索应过滤");

            HttpResponse<String> pkPlan = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/query-plan"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pkPlan.statusCode());
            assertTrue(pkPlan.body().contains("PRIMARY_KEY_LOOKUP"));
            assertTrue(pkPlan.body().contains("\"acceptable\":true"));

            HttpResponse<String> scanPlan = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/query-plan?mode=scan"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, scanPlan.statusCode());
            assertTrue(scanPlan.body().contains("FULL_SCAN"));
            assertTrue(scanPlan.body().contains("ADD_INDEX"));
        } finally {
            running.close();
        }
    }

    @Test
    void concurrentHttpRequestsAreHandledSafely(@TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) Path dataDir) throws Exception {
        HyperFlowServer.Running running = HyperFlowServer.start(0, dataDir);
        try {
            String base = "http://127.0.0.1:" + running.port();
            HttpClient client = HttpClient.newHttpClient();
            int threads = 8;
            int perThread = 10;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            try {
                for (int t = 0; t < threads; t++) {
                    int tid = t;
                    futures.add(pool.submit(() -> {
                        start.await();
                        int created = 0;
                        for (int i = 0; i < perThread; i++) {
                            long id = 1000L + tid * 100L + i;
                            HttpResponse<String> response = client.send(
                                    HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                                            .header("Content-Type", "application/json")
                                            .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                                            .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                                            .POST(HttpRequest.BodyPublishers.ofString(
                                                    "{\"id\":" + id + ",\"owner_user_id\":\"alice\",\"amount\":" + i + "}"))
                                            .build(), HttpResponse.BodyHandlers.ofString());
                            if (response.statusCode() == 201) {
                                created++;
                            }
                        }
                        return created;
                    }));
                }
                start.countDown();
                pool.shutdown();
                assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
                int total = 0;
                for (Future<Integer> f : futures) {
                    total += f.get();
                }
                assertEquals(threads * perThread, total, "并发创建全部成功");

                HttpResponse<String> list = client.send(
                        HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                                .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, list.statusCode());
                int records = list.body().split("\"id\":", -1).length - 1;
                assertEquals(threads * perThread, records, "并发写入无丢失");
            } finally {
                pool.shutdownNow();
            }
        } finally {
            running.close();
        }
    }

    @Test
    void errorResponseEscapesQuotesAndBackslashes(@TempDir Path dataDir) throws Exception {
        HyperFlowServer.Running running = HyperFlowServer.start(0, dataDir);
        try {
            String base = "http://127.0.0.1:" + running.port();
            // 非法 JSON 转义触发 "Invalid escape: \q"，若直接拼接异常消息会产出非法 JSON
            HttpResponse<String> bad = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"id\":1,\"bad\":\"a\\qb\"}"))
                            .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, bad.statusCode());
            Map<String, Object> body = JsonCodec.parseObject(bad.body());
            assertNotNull(body.get("error"), "错误响应必须是合法 JSON: " + bad.body());
        } finally {
            running.close();
        }
    }
}
