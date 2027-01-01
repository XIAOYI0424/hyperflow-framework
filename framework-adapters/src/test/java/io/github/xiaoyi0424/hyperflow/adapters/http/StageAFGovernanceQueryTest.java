package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.business.BusinessGateway;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.CrudRecordQueryAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AF~AI 集成验收：通用启动器暴露业务网关与序列器、
 * 业务动作结构化错误响应、MCP 查询适配器支持条件查询。
 */
class StageAFGovernanceQueryTest {

    private static ModelDef productModel() {
        return new ModelDef("Product", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("name", FieldType.STRING).required(),
                        FieldDef.of("price", FieldType.DECIMAL)));
    }

    @Test
    void runningAppExposesGatewayAndSequencerWithStructuredErrors() throws Exception {
        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(productModel())
                .withAction("boom", (JsonCommand cmd, BizContext ctx) -> {
                    throw new IllegalArgumentException("非法参数: count 必须为正整数");
                })
                .start(0);
        try {
            assertNotNull(app.gateway(), "Running 暴露业务网关");
            assertNotNull(app.sequencer(), "Running 暴露宿主序列器");
            assertEquals(1L, app.sequencer().next("test.seq"));
            assertEquals(1L, app.sequencer().current("test.seq"));

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> res = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/actions/boom"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, res.statusCode());
            Map<String, Object> body = JsonCodec.parseObject(res.body());
            assertEquals("BAD_REQUEST", body.get("error"), "错误码结构化");
            assertTrue(String.valueOf(body.get("detail")).contains("count"), "detail 携带业务原因");
        } finally {
            app.close();
        }
    }

    @Test
    void crudRecordQueryAdapterSupportsConditionalQuery() {
        InMemoryExecutionPlanStore plans = new InMemoryExecutionPlanStore();
        plans.put(new ModelCompiler().compile(productModel()));
        InMemoryRecordStore store = new InMemoryRecordStore();
        CrudEngine engine = new CrudEngine(store, new AttributePermissionProvider());
        CrudRecordQueryAdapter adapter = new CrudRecordQueryAdapter(plans, engine);
        BizContext ctx = new BizContext("t1", "alice", "tr", "rq",
                Map.of("hf.dataPerm", "all", "hf.columnPerm", "all"));
        engine.create(plans.latest("Product").orElseThrow(),
                Map.of("id", 1L, "owner_user_id", "alice", "name", "A", "price", 10), ctx);
        engine.create(plans.latest("Product").orElseThrow(),
                Map.of("id", 2L, "owner_user_id", "alice", "name", "A", "price", 30), ctx);
        engine.create(plans.latest("Product").orElseThrow(),
                Map.of("id", 3L, "owner_user_id", "alice", "name", "B", "price", 20), ctx);

        RecordQueryResult page1 = adapter.query("Product",
                RecordQuery.none().withFilter("name", "A")
                        .withOrder(RecordQuery.Order.desc("price")).page(1, 1), ctx);
        assertEquals(2, page1.total());
        assertEquals(1, page1.items().size());
        assertEquals(2L, ((Number) page1.items().get(0).get("id")).longValue(), "price 降序取第一页");

        RecordQueryResult all = adapter.query("Product", RecordQuery.none(), ctx);
        assertEquals(3, all.total());

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> adapter.query("Missing", RecordQuery.none(), ctx));
        assertTrue(unknown.getMessage().contains("Unknown model"));
    }

    @Test
    void businessGatewayFromRunningAppQueriesWithGovernance() throws Exception {
        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModel(productModel())
                .start(0);
        try {
            BusinessGateway gateway = app.gateway();
            BizContext ctx = new BizContext("t1", "alice", "tr", "rq",
                    Map.of("hf.dataPerm", "all", "hf.columnPerm", "all"));
            gateway.validate("Product", Map.of("id", 1L, "tenant_id", "t1",
                    "owner_user_id", "alice", "name", "键盘", "price", 199));
            IllegalArgumentException rule = assertThrows(IllegalArgumentException.class, () -> {
                Map<String, Object> bad = new java.util.LinkedHashMap<>();
                bad.put("id", 2L);
                bad.put("tenant_id", "t1");
                bad.put("owner_user_id", "alice");
                bad.put("name", null);
                bad.put("price", 199);
                gateway.validate("Product", bad);
            });
            assertTrue(rule.getMessage().contains("name"));

            assertEquals(0, gateway.list("Product", ctx).size(), "创建前为空");
        } finally {
            app.close();
        }
    }
}
