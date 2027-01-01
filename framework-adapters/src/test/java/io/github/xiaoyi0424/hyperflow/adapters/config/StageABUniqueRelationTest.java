package io.github.xiaoyi0424.hyperflow.adapters.config;

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AB 端到端：JSON 配置中的 unique 约束与一对多关系经 HTTP 生效。 */
class StageABUniqueRelationTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private static final String CONFIG = """
            {"models": [
              {"name": "Order", "version": 1, "fields": [
                {"name": "id", "type": "LONG", "primaryKey": true},
                {"name": "code", "type": "STRING", "required": true, "unique": true}
              ], "relations": [
                {"name": "items", "childModel": "OrderItem", "childForeignKey": "order_id"}
              ]},
              {"name": "OrderItem", "version": 1, "fields": [
                {"name": "id", "type": "LONG", "primaryKey": true},
                {"name": "order_id", "type": "LONG", "required": true},
                {"name": "sku", "type": "STRING", "required": true}
              ]}
            ]}
            """;

    private HttpResponse<String> post(String base, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                        .header("Content-Type", "application/json")
                        .header("X-Data-Perm", "all").header("X-Column-Perm", "all")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String base, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                        .header("X-Data-Perm", "all").header("X-Column-Perm", "all")
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void uniqueAndOneToManyWorkOverHttp() throws Exception {
        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfigJson(CONFIG).start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            assertEquals(201, post(base, "/api/t_order", "{\"id\":1,\"code\":\"ORD-1\"}").statusCode());
            assertEquals(400, post(base, "/api/t_order", "{\"id\":2,\"code\":\"ORD-1\"}").statusCode(),
                    "重复唯一字段应 400");
            assertEquals(201, post(base, "/api/t_order", "{\"id\":2,\"code\":\"ORD-2\"}").statusCode());

            assertEquals(201, post(base, "/api/t_order_item", "{\"id\":10,\"order_id\":1,\"sku\":\"A\"}")
                    .statusCode());
            assertEquals(201, post(base, "/api/t_order_item", "{\"id\":11,\"order_id\":1,\"sku\":\"B\"}")
                    .statusCode());
            assertEquals(201, post(base, "/api/t_order_item", "{\"id\":12,\"order_id\":2,\"sku\":\"C\"}")
                    .statusCode());

            HttpResponse<String> children = get(base, "/api/t_order/1/items");
            assertEquals(200, children.statusCode());
            assertTrue(children.body().contains("\"sku\":\"A\""));
            assertTrue(children.body().contains("\"sku\":\"B\""));
            assertFalse(children.body().contains("\"sku\":\"C\""));
            assertEquals(404, get(base, "/api/t_order/1/unknown-rel").statusCode());
        }
    }
}
