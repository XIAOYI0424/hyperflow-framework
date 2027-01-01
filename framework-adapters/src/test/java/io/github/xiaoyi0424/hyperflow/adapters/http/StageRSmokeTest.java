package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 R · 可运行服务端到端冒烟测试：
 * 启动 HyperFlowServer（文件持久化 + 治理链）后逐一验证全部暴露端点。
 */
class StageRSmokeTest {

    private HyperFlowServer.Running running;
    private final HttpClient client = HttpClient.newHttpClient();

    @AfterEach
    void tearDown() {
        if (running != null) {
            running.close();
        }
    }

    private String get(String base, String path) throws Exception {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + "|" + r.body();
    }

    private String post(String base, String path, String body) throws Exception {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + "|" + r.body();
    }

    @Test
    void allEndpointsSmoke(@TempDir(cleanup = CleanupMode.NEVER) Path dataDir) throws Exception {
        running = HyperFlowServer.start(0, dataDir);
        String base = "http://127.0.0.1:" + running.port();

        // 1. POST 创建订单
        String create = post(base, "/api/t_order",
                "{\"id\":1,\"owner_user_id\":\"alice\",\"amount\":50,\"internal_note\":\"secret\"}");
        assertTrue(create.startsWith("201"), "POST 创建订单: " + create);
        assertTrue(create.contains("******"), "敏感字段脱敏");

        // 2. GET 列表
        String list = get(base, "/api/t_order");
        assertTrue(list.startsWith("200"), "GET 列表");
        assertTrue(list.contains("\"id\":1"), "记录存在");

        // 3. GET by ID
        String byId = get(base, "/api/t_order/1");
        assertTrue(byId.startsWith("200"), "GET by ID");

        // 4. OpenAPI
        String openapi = get(base, "/openapi.json");
        assertTrue(openapi.startsWith("200"), "OpenAPI");
        assertTrue(openapi.contains("t_order"), "OpenAPI 包含模型表");

        // 5. Prometheus 指标
        String metrics = get(base, "/metrics");
        assertTrue(metrics.startsWith("200"), "Prometheus 指标");
        assertTrue(metrics.contains("hyperflow_traffic"), "指标包含 traffic");

        // 6. 合规审计
        String compliance = get(base, "/compliance");
        assertTrue(compliance.startsWith("200"), "合规审计");
        assertTrue(compliance.contains("\"compliant\""), "合规字段");

        // 7. 调优建议
        String tuning = get(base, "/tuning");
        assertTrue(tuning.startsWith("200"), "调优建议");
        assertTrue(tuning.contains("action"), "调优 action 字段");

        // 8. 架构巡检
        String archAudit = get(base, "/audit/architecture");
        assertTrue(archAudit.startsWith("200"), "架构巡检");
        assertTrue(archAudit.contains("\"passed\""), "巡检 passed 字段");

        // 9. ADR
        String adr = get(base, "/adr");
        assertTrue(adr.startsWith("200"), "ADR");

        // 10. 运维知识检索
        String knowledge = get(base, "/knowledge?q=redis");
        assertTrue(knowledge.startsWith("200"), "知识检索");

        // 11. 查询计划
        String queryPlan = get(base, "/query-plan");
        assertTrue(queryPlan.startsWith("200"), "查询计划");
        assertTrue(queryPlan.contains("PRIMARY_KEY_LOOKUP"), "查询计划类型");

        // 12. DELETE
        HttpResponse<String> del = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order/1"))
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(204, del.statusCode(), "DELETE");
    }
}
