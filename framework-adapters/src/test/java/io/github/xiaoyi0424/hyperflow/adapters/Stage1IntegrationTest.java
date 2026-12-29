package io.github.xiaoyi0424.hyperflow.adapters;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.http.CrudHttpAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.http.OpenApiGenerator;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 1 端到端验收：声明 Model → 自动 CRUD/权限/稳定性 + HTTP + OpenAPI + 代码生成。 */
class Stage1IntegrationTest {

    private static ExecutionPlan plan() {
        ModelDef model = new ModelDef("Order", 1, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive()));
        return new ModelCompiler().compile(model);
    }

    @Test
    void crudInjectsTenantAndDataAndColumnPermission() {
        ExecutionPlan plan = plan();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        BizContext alice = new BizContext("t1", "alice", "", "r1",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        BizContext bob = new BizContext("t1", "bob", "", "r2",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        BizContext otherTenant = new BizContext("t2", "alice", "", "r3",
                Map.of("hf.dataPerm", "all", "hf.columnPerm", "all"));

        Map<String, Object> created = engine.create(plan,
                Map.of("id", 100L, "owner_user_id", "alice", "amount", 42, "internal_note", "secret"), alice);
        assertEquals("t1", created.get("tenant_id"), "租户隔离自动注入");

        assertEquals(1, engine.list(plan, alice).size(), "本人可见");
        assertEquals(0, engine.list(plan, bob).size(), "他人不可见（行级权限）");
        assertEquals(0, engine.list(plan, otherTenant).size(), "跨租户不可见");

        BizContext noColumnPerm = new BizContext("t1", "alice", "", "r4", Map.of("hf.dataPerm", "self"));
        assertFalse(engine.list(plan, noColumnPerm).get(0).containsKey("internal_note"),
                "敏感列按列级权限隐藏");

        assertThrows(IllegalArgumentException.class,
                () -> engine.create(plan, Map.of("id", 101L, "owner_user_id", "alice"), alice),
                "必填字段缺失应拦截");
    }

    @Test
    void httpCrudAndOpenApiEndToEnd() throws Exception {
        ExecutionPlan plan = plan();
        ExecutionPlanStore store = new InMemoryExecutionPlanStore();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        List<StabilityStage> stages = List.of(
                new TimeoutStage(2, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(8), 100, 2));
        CrudHttpAdapter adapter = new CrudHttpAdapter(store, engine, stages);
        adapter.register(plan);

        HttpServer server = adapter.start(0);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> post = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                            .header("Content-Type", "application/json")
                            .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                            .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"id\":7,\"owner_user_id\":\"alice\",\"amount\":99}"))
                            .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, post.statusCode(), "POST body: " + post.body());

            HttpResponse<String> get = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                            .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                            .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, get.statusCode());
            assertTrue(get.body().contains("\"amount\":99"), "GET body: " + get.body());

            HttpResponse<String> openapi = client.send(HttpRequest.newBuilder(URI.create(base + "/openapi.json"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, openapi.statusCode());
            assertTrue(openapi.body().contains("/api/t_order"));
            assertTrue(openapi.body().contains("Order"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openApiGeneratorBuildsSpec() {
        Map<String, Object> doc = OpenApiGenerator.generate(List.of(plan()));
        assertEquals("3.0.3", doc.get("openapi"));
        assertTrue(((Map<?, ?>) doc.get("paths")).containsKey("/api/t_order"));
    }

    @Test
    void crudFailsClosedOnUnknownPermissionAndRejectsTypeMismatch() {
        ExecutionPlan plan = plan();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        BizContext creator = new BizContext("t1", "alice", "", "r1",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        engine.create(plan, Map.of("id", 1L, "owner_user_id", "alice", "amount", 10), creator);

        BizContext unknownPerm = new BizContext("t1", "alice", "", "r2",
                Map.of("hf.dataPerm", "bogus", "hf.columnPerm", "all"));
        assertTrue(engine.list(plan, unknownPerm).isEmpty(), "未知数据权限策略应 fail-closed");

        assertThrows(IllegalArgumentException.class,
                () -> engine.create(plan, Map.of("id", 2L, "owner_user_id", "alice", "amount", "not-a-number"), creator),
                "类型不匹配应拦截");
        assertThrows(IllegalArgumentException.class,
                () -> engine.create(plan, Map.of("id", 3L, "owner_user_id", "alice", "amount", 10, "ghost", 1), creator),
                "未知字段应拦截");
    }

    @Test
    void httpDeleteAndErrorMapping() throws Exception {
        ExecutionPlan plan = plan();
        CrudEngine engine = new CrudEngine(new InMemoryRecordStore(), new AttributePermissionProvider());
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, List.of());
        adapter.register(plan);
        HttpServer server = adapter.start(0);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();
            String auth = "t1";

            HttpResponse<String> bad = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order/999"))
                    .header("X-Tenant-Id", auth).header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, bad.statusCode(), "不存在资源返回 400");

            HttpResponse<String> created = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                    .header("X-Tenant-Id", auth).header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"id\":55,\"owner_user_id\":\"alice\",\"amount\":1}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, created.statusCode());

            HttpResponse<String> deleted = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order/55"))
                    .header("X-Tenant-Id", auth).header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, deleted.statusCode());

            HttpResponse<String> after = client.send(HttpRequest.newBuilder(URI.create(base + "/api/t_order/55"))
                    .header("X-Tenant-Id", auth).header("X-User-Id", "alice")
                    .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, after.statusCode(), "删除后应不可见");
        } finally {
            server.stop(0);
        }
    }
}
