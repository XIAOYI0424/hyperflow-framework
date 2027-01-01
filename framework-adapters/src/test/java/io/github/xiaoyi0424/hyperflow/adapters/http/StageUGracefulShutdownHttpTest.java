package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.control.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 U · 优雅停机 HTTP 端到端验收：
 * 探针（/health/live、/health/ready）、drain 期间新请求 503、在途请求排空归零。
 */
class StageUGracefulShutdownHttpTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> get(String base, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String base, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void probesAndDrainRejectNewRequests(@TempDir(cleanup = CleanupMode.NEVER) Path dataDir) throws Exception {
        try (HyperFlowServer.Running running = HyperFlowServer.start(0, dataDir)) {
            String base = "http://127.0.0.1:" + running.port();

            // 正常运行：存活与就绪探针均为 200
            assertEquals(200, get(base, "/health/live").statusCode());
            assertEquals(200, get(base, "/health/ready").statusCode());
            assertEquals(201, post(base, "/api/t_order",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"amount\":10}").statusCode());

            // 触发 drain：就绪探针转 503，存活探针仍 200，新 API 请求被 503 拒绝
            assertTrue(running.drain(2000));
            assertFalse(running.shutdown().accepting());
            assertEquals(200, get(base, "/health/live").statusCode());
            HttpResponse<String> ready = get(base, "/health/ready");
            assertEquals(503, ready.statusCode());
            assertTrue(ready.body().contains("DRAINING"));
            HttpResponse<String> rejected = post(base, "/api/t_order",
                    "{\"id\":2,\"owner_user_id\":\"alice\",\"amount\":20}");
            assertEquals(503, rejected.statusCode());
            assertTrue(rejected.body().contains("SHUTTING_DOWN"));
        }
    }

    @Test
    void readyProbeReflectsDownstreamHealth() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean healthy = new java.util.concurrent.atomic.AtomicBoolean(true);
        try (HyperFlowServer.Running running = HyperFlowServer.start(
                0, new InMemoryRecordStore(), "probe-test", healthy::get)) {
            String base = "http://127.0.0.1:" + running.port();
            assertEquals(200, get(base, "/health/live").statusCode());
            assertEquals(200, get(base, "/health/ready").statusCode());

            healthy.set(false);
            HttpResponse<String> unhealthy = get(base, "/health/ready");
            assertEquals(503, unhealthy.statusCode());
            assertTrue(unhealthy.body().contains("UNHEALTHY"));
            assertEquals(200, get(base, "/health/live").statusCode(), "存活探针不受下游健康影响");

            healthy.set(true);
            assertEquals(200, get(base, "/health/ready").statusCode());
        }
    }

    @Test
    void drainWaitsForInFlightRequestToComplete() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StabilityStage blocker = new StabilityStage() {
            @Override
            public String name() {
                return "drain-test-blocker";
            }

            @Override
            public int order() {
                return 0;
            }

            @Override
            public <C, R> R execute(C command, io.github.xiaoyi0424.hyperflow.domain.context.BizContext context,
                                    PipelineNext<C, R> next) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("blocker release timeout");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return next.proceed(command, context);
            }
        };
        ExecutionPlan plan = new ModelCompiler().compile(HyperFlowServer.orderModel());
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(),
                new AttributePermissionProvider(), new DataMaskingPolicy(Map.of()));
        GracefulShutdown shutdown = new GracefulShutdown();
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, List.of(blocker))
                .withGracefulShutdown(shutdown);
        adapter.register(plan);
        com.sun.net.httpserver.HttpServer server = adapter.start(0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            AtomicReference<HttpResponse<String>> inFlightResp = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    inFlightResp.set(post(base, "/api/t_order",
                            "{\"id\":9,\"owner_user_id\":\"alice\",\"amount\":99}"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            worker.start();
            assertTrue(entered.await(3, TimeUnit.SECONDS), "在途请求应进入管道");

            AtomicReference<Boolean> drained = new AtomicReference<>();
            Thread drainer = new Thread(() -> drained.set(shutdown.drain(3000)));
            drainer.start();
            Thread.sleep(50);
            assertEquals(1, shutdown.inFlight(), "在途请求应被计入并等待");
            assertEquals(503, post(base, "/api/t_order",
                    "{\"id\":10,\"owner_user_id\":\"alice\",\"amount\":1}").statusCode(),
                    "drain 期间新请求应被拒绝");

            release.countDown();
            worker.join(4000);
            drainer.join(4000);
            assertEquals(201, inFlightResp.get().statusCode(), "在途请求应正常完成");
            assertEquals(Boolean.TRUE, drained.get(), "在途请求归零后 drain 应成功");
            assertEquals(0, shutdown.inFlight());
        } finally {
            server.stop(0);
        }
    }
}
