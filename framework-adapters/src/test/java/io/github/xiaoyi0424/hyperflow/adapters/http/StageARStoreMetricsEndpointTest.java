package io.github.xiaoyi0424.hyperflow.adapters.http;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AR 端到端：/metrics 在黄金四指标后附带存储「模型×操作」指标段。 */
class StageARStoreMetricsEndpointTest {

    @Test
    void metricsExposesStoreSectionAfterCrudTraffic() throws Exception {
        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfigJson("""
                        {"name":"Order","version":1,"tenantScoped":true,"dataPermField":"owner_user_id",
                         "fields":[
                           {"name":"id","type":"LONG","primaryKey":true},
                           {"name":"tenant_id","type":"STRING","required":true},
                           {"name":"owner_user_id","type":"STRING","required":true},
                           {"name":"amount","type":"DECIMAL","required":true}
                         ]}
                        """)
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();
            HttpClient client = HttpClient.newHttpClient();
            client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "all").header("X-Column-Perm", "all")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"id\":1,\"owner_user_id\":\"alice\",\"amount\":10}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                    .header("X-Data-Perm", "all").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());

            HttpResponse<String> metrics = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            String body = metrics.body();
            assertTrue(body.contains("hyperflow_traffic"), "黄金四指标仍在前段");
            assertTrue(body.contains("hyperflow_store_total{model=\"t_order\",op=\"insert\"} 1"));
            assertTrue(body.contains("hyperflow_store_total{model=\"t_order\",op=\"findAll\"} 1"));
            assertTrue(body.contains("hyperflow_store_failures{model=\"t_order\",op=\"insert\"} 0"));
        }
    }
}
