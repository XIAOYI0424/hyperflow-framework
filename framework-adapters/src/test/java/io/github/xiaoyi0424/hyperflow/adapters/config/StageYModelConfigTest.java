package io.github.xiaoyi0424.hyperflow.adapters.config;

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 Y：JSON 模型配置加载 + 校验规则 + 缓存声明在通用启动器中端到端生效。 */
class StageYModelConfigTest {

    private final HttpClient client = HttpClient.newHttpClient();

    private static final String PRODUCT_CONFIG = """
            {
              "models": [
                {
                  "name": "Product",
                  "version": 2,
                  "tenantScoped": true,
                  "dataPermField": "owner_user_id",
                  "cacheTtlSec": 30,
                  "fields": [
                    {"name": "id", "type": "LONG", "primaryKey": true},
                    {"name": "tenant_id", "type": "STRING", "required": true},
                    {"name": "owner_user_id", "type": "STRING", "required": true},
                    {"name": "name", "type": "STRING", "required": true, "label": "商品名"},
                    {"name": "price", "type": "DECIMAL", "required": true},
                    {"name": "status", "type": "STRING"},
                    {"name": "note", "type": "STRING", "sensitive": true, "indexed": true}
                  ],
                  "rules": [
                    {"field": "price", "min": 0.01, "max": 10000},
                    {"field": "status", "enum": ["PENDING", "PAID"]},
                    {"field": "name", "minLength": 2, "maxLength": 16, "pattern": "^[a-z0-9_-]+$"}
                  ]
                }
              ]
            }
            """;

    private HttpRequest.Builder req(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all");
    }

    private HttpResponse<String> post(String base, String path, String body) throws Exception {
        return client.send(req(base + path).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void jsonConfigDeclaresModelWithFieldsRulesAndCache(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("models.json");
        Files.writeString(file, PRODUCT_CONFIG, StandardCharsets.UTF_8);
        List<ModelDef> models = ModelConfigLoader.load(file);
        assertEquals(1, models.size());
        ModelDef product = models.get(0);
        assertEquals("Product", product.name());
        assertEquals(2, product.version());
        assertTrue(product.tenantScoped());
        assertEquals("owner_user_id", product.dataPermField());
        assertEquals(30, product.cacheTtlSec());
        assertEquals(7, product.fields().size());

        Map<String, FieldDef> fields = new java.util.LinkedHashMap<>();
        for (FieldDef field : product.fields()) {
            fields.put(field.name(), field);
        }
        FieldDef id = fields.get("id");
        assertTrue(id.primaryKey());
        assertFalse(id.nullable());
        assertTrue(id.unique());
        FieldDef name = fields.get("name");
        assertEquals("商品名", name.label());
        assertFalse(name.nullable());
        FieldDef note = fields.get("note");
        assertTrue(note.sensitive());
        assertTrue(note.indexed());
        assertTrue(note.nullable());
        assertFalse(note.unique());

        assertEquals(3, product.fieldRules().size());
        assertEquals(0.01, product.fieldRules().get("price").min());
        assertEquals(10000.0, product.fieldRules().get("price").max());
        assertTrue(product.fieldRules().get("status").enumValues().contains("PAID"));
        assertEquals(16, product.fieldRules().get("name").maxLength());

        // 单对象与顶层数组两种写法兼容
        List<ModelDef> single = ModelConfigLoader.parse("""
                {"name":"Tag","fields":[{"name":"id","type":"LONG","pk":true},
                 {"name":"title","type":"STRING","index":true,"unique":true,"nullable":false}]}
                """);
        assertEquals(1, single.size());
        assertEquals(0, single.get(0).cacheTtlSec());
        assertEquals(1, ModelConfigLoader.parse("""
                [{"name":"Point","fields":[{"name":"id","type":"LONG","primaryKey":true}]}]
                """).size());
    }

    @Test
    void invalidModelConfigsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("not-json"));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("{}"));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("{\"models\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                {"name":"Bad","fields":[{"name":"id","type":"UNKNOWN","primaryKey":true}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                {"name":"Bad","fields":[]}
                """));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                {"name":"Bad","fields":[{"name":"id","type":"LONG","primaryKey":true}],"rules":{}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                {"name":"Bad","fields":[{"name":"id","type":"LONG","primaryKey":true}],
                 "rules":[{"field":"id","enum":"not-array"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                {"name":"Bad","fields":[{"name":"id","type":"LONG","primaryKey":true}],
                 "rules":[{"field":"id","min":1},{"field":"id","max":2}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> ModelConfigLoader.parse("""
                [1, 2]
                """));
    }

    @Test
    void applicationAppliesJsonModelRulesAndCacheTtl() throws Exception {
        Map<String, Object> cacheData = new ConcurrentHashMap<>();
        AtomicInteger puts = new AtomicInteger();
        CachePort cache = new CachePort() {
            @Override
            public Optional<Object> get(String key) {
                return Optional.ofNullable(cacheData.get(key));
            }

            @Override
            public void put(String key, Object value, long ttlSeconds) {
                puts.incrementAndGet();
                cacheData.put(key, value);
            }

            @Override
            public void evict(String key) {
                cacheData.remove(key);
            }
        };

        try (HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfigJson(PRODUCT_CONFIG)
                .withCache(cache)
                .start(0)) {
            String base = "http://127.0.0.1:" + app.port();

            assertEquals(400, post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"phone\",\"price\":0}").statusCode());
            assertEquals(400, post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"phone\",\"price\":10,\"status\":\"BAD\"}")
                    .statusCode());
            assertEquals(400, post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"UPPER\",\"price\":10}").statusCode());
            assertEquals(400, post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"a\",\"price\":10}").statusCode());

            HttpResponse<String> created = post(base, "/api/t_product",
                    "{\"id\":1,\"owner_user_id\":\"alice\",\"name\":\"phone-1\",\"price\":10.5,\"status\":\"PAID\"}");
            assertEquals(201, created.statusCode());
            assertTrue(created.body().contains("\"tenant_id\":\"t1\""));

            HttpResponse<String> first = client.send(req(base + "/api/t_product/1").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, first.statusCode());
            int putsAfterFirst = puts.get();
            assertTrue(putsAfterFirst >= 1, "按 ID 查询后应写入缓存");

            HttpResponse<String> second = client.send(req(base + "/api/t_product/1").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, second.statusCode());
            assertEquals(putsAfterFirst, puts.get(), "第二次按 ID 查询应命中缓存不再回源");
            assertTrue(second.body().contains("phone-1"));

            HttpResponse<String> deleted = client.send(req(base + "/api/t_product/1").DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(204, deleted.statusCode());
            assertFalse(cacheData.containsKey("crud:Product:1"), "删除后缓存应失效");
        }
    }
}
