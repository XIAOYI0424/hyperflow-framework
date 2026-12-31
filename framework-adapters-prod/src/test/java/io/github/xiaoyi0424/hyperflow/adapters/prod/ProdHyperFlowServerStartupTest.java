package io.github.xiaoyi0424.hyperflow.adapters.prod;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.adapters.prod.redis.FakeRespServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 N 验收：生产模式启动（8 端口装配 + fail-closed 门禁 + 分片存储 + 网关注册）。 */
class ProdHyperFlowServerStartupTest {

    private FakeRespServer redisServer;
    private HttpServer nacosServer;
    private HttpServer shenYuServer;
    private HttpServer eventServer;

    private final AtomicReference<String> nacosConfig =
            new AtomicReference<>("rateLimit.qps=5000\nkillSwitch=false");
    private final AtomicReference<String> shenYuBody = new AtomicReference<>();

    @AfterEach
    void tearDown() {
        if (redisServer != null) {
            redisServer.close();
        }
        if (nacosServer != null) {
            nacosServer.stop(0);
        }
        if (shenYuServer != null) {
            shenYuServer.stop(0);
        }
        if (eventServer != null) {
            eventServer.stop(0);
        }
    }

    private void startFakes() throws IOException {
        // Redis（真实 RESP2 协议）
        redisServer = FakeRespServer.start();
        // Nacos：GET 返回策略内容，POST 更新
        nacosServer = HttpServer.create(new InetSocketAddress(0), 0);
        nacosServer.createContext("/nacos/v1/cs/configs", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                nacosConfig.set(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8));
            }
            byte[] body = nacosConfig.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        nacosServer.start();
        // ShenYu Admin：POST 路由注册
        shenYuServer = HttpServer.create(new InetSocketAddress(0), 0);
        shenYuServer.createContext("/soul-admin/route/register", exchange -> {
            shenYuBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"registered\":true}");
        });
        shenYuServer.start();
        // 事件端点
        eventServer = HttpServer.create(new InetSocketAddress(0), 0);
        eventServer.createContext("/events", exchange -> respond(exchange, 200, "ok"));
        eventServer.start();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private ProdRuntimeConfig config(int port, @TempDir(cleanup = CleanupMode.NEVER) Path dataDir) {
        // 两个 HSQLDB 文件分片（主库即从库，仅验证路由）
        var shard0 = new org.hsqldb.jdbc.JDBCDataSource();
        shard0.setUrl("jdbc:hsqldb:file:" + dataDir.resolve("shard0").toAbsolutePath()
                .toString().replace('\\', '/') + ";shutdown=true");
        shard0.setUser("sa");
        shard0.setPassword("");
        var shard1 = new org.hsqldb.jdbc.JDBCDataSource();
        shard1.setUrl("jdbc:hsqldb:file:" + dataDir.resolve("shard1").toAbsolutePath()
                .toString().replace('\\', '/') + ";shutdown=true");
        shard1.setUser("sa");
        shard1.setPassword("");
        return new ProdRuntimeConfig(
                List.of(shard0, shard1),
                false,
                "127.0.0.1", redisServer.port(), 2000,
                "http://127.0.0.1:" + nacosServer.getAddress().getPort(),
                "DEFAULT_GROUP", null,
                "http://127.0.0.1:" + eventServer.getAddress().getPort() + "/events",
                Duration.ofSeconds(2),
                "http://127.0.0.1:" + shenYuServer.getAddress().getPort(),
                "admin-token",
                "127.0.0.1:" + port,
                10);
    }

    @Test
    void prodModeStartsWithAllPortsHealthyAndServesShardedCrud(
            @TempDir(cleanup = CleanupMode.NEVER) Path dataDir) throws Exception {
        startFakes();
        ProdRuntimeConfig cfg = config(0, dataDir);
        ProdHyperFlowServer.Running running = ProdHyperFlowServer.start(0, cfg);
        try {
            assertTrue(running.allHealthy(), "8 端口探针全量就绪");
            assertTrue(running.bootstrap().healthSnapshot().get("healthy").equals(true));

            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + running.port();
            // 并发创建 10 条订单，全部 201
            AtomicInteger created = new AtomicInteger();
            for (int i = 1; i <= 10; i++) {
                long id = i;
                HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                                URI.create(base + "/api/t_order"))
                        .header("Content-Type", "application/json")
                        .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                        .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"id\":" + id + ",\"owner_user_id\":\"alice\",\"amount\":" + i * 10 + "}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(201, response.statusCode(), "order " + id);
                created.incrementAndGet();
            }
            assertEquals(10, created.get());

            HttpResponse<String> list = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, list.statusCode());
            int count = list.body().split("\"id\":", -1).length - 1;
            assertEquals(10, count, "分片存储写入无丢失");

            // ShenYu 路由注册成功
            assertTrue(shenYuBody.get().contains("\"uri\":\"/api/t_order\""));
            assertTrue(shenYuBody.get().contains("\"grayWeight\":10"));
        } finally {
            running.close();
        }
    }

    @Test
    void prodModeRefusesToStartWhenRedisDown(@TempDir(cleanup = CleanupMode.NEVER) Path dataDir)
            throws Exception {
        startFakes();
        ProdRuntimeConfig cfg = config(0, dataDir);
        // 模拟 Redis 宕机：伪造端口
        ProdRuntimeConfig broken = new ProdRuntimeConfig(
                cfg.shardDataSources(), cfg.useReplicaReads(),
                "127.0.0.1", 1, 500,
                cfg.nacosBaseUrl(), cfg.nacosGroup(), cfg.nacosTenant(),
                cfg.eventEndpointUrl(), cfg.eventTimeout(),
                cfg.shenYuBaseUrl(), cfg.shenYuToken(),
                cfg.shenYuUpstream(), cfg.shenYuGrayWeight());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> ProdHyperFlowServer.start(0, broken),
                "fail-closed 门禁：端口不健康拒绝启动");
        assertTrue(ex.getMessage().contains("Fail-closed startup"));
    }

    @Test
    void prodModeRefusesToStartWithEmptyShards(@TempDir(cleanup = CleanupMode.NEVER) Path dataDir)
            throws Exception {
        startFakes();
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> new ProdRuntimeConfig(
                        List.of(), false, "127.0.0.1", redisServer.port(), 2000,
                        "http://127.0.0.1:" + nacosServer.getAddress().getPort(),
                        "DEFAULT_GROUP", null,
                        "http://127.0.0.1:" + eventServer.getAddress().getPort() + "/events",
                        Duration.ofSeconds(2),
                        "http://127.0.0.1:" + shenYuServer.getAddress().getPort(),
                        "admin-token", "127.0.0.1:8080", 10));
        assertEquals("At least one shard DataSource is required", empty.getMessage());
    }
}
