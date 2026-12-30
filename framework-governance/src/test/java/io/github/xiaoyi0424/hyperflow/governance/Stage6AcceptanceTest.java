package io.github.xiaoyi0424.hyperflow.governance;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.auth.JwtTokenService;
import io.github.xiaoyi0424.hyperflow.action.auth.RbacAuthorizer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.auth.HeaderTokenVerifier;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.CrudRecordQueryAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.PipelineMcpGovernance;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.PipelineMcpTransportGuard;
import io.github.xiaoyi0424.hyperflow.adapters.outbox.InMemoryOutboxPort;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.plugins.ai.LlmAiModelAdapter;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.McpServer;
import io.github.xiaoyi0424.hyperflow.plugins.manager.PluginDescriptor;
import io.github.xiaoyi0424.hyperflow.plugins.manager.PluginManager;
import io.github.xiaoyi0424.hyperflow.plugins.manager.PluginRegistry;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.transport.BearerTokenIdentityResolver;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.transport.McpHttpTransport;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;
import io.github.xiaoyi0424.hyperflow.stability.policy.StabilityPolicyRepository;
import io.github.xiaoyi0424.hyperflow.stability.ratelimit.RateLimitStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 6 端到端验收：HTTP MCP + JWT/RBAC + 真实 LLM 适配与降级 + 插件版本治理，
 * 验证底座治理（权限/审计/Outbox/稳定性管道）不回退。
 */
class Stage6AcceptanceTest {

    private static final String REQUIREMENT = """
            model: Refund
            tenantScoped: true
            dataPermField: owner_user_id
            expectedQps: 500
            fields: id:LONG:pk, owner_user_id:STRING:required, amount:DECIMAL:required, internal_note:STRING:sensitive
            """;

    private static final class Harness implements AutoCloseable {
        final JwtTokenService jwt = new JwtTokenService("secret", 3600);
        final RbacAuthorizer rbac = new RbacAuthorizer();
        final CollectingAuditSink auditSink = new CollectingAuditSink();
        final InMemoryOutboxPort outbox = new InMemoryOutboxPort();
        final InMemoryExecutionPlanStore planStore = new InMemoryExecutionPlanStore();
        final StabilityPolicyRepository policies = new StabilityPolicyRepository();
        final PermissionProvider permissionProvider = new PermissionProvider() {
            @Override
            public String name() {
                return "identity-permission";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                // HTTP MCP 不接收客户端权限头，默认 self 且敏感列默认隐藏
                return context.attributes().getOrDefault(
                        modelName.endsWith(".columns") ? "hf.columnPerm" : "hf.dataPerm",
                        modelName.endsWith(".columns") ? "tenant" : "self");
            }
        };
        final CrudEngine crudEngine = new CrudEngine(new InMemoryRecordStore(), permissionProvider);
        final StabilityPipeline pipeline;
        final PipelineMcpGovernance governance;
        final McpServer server;
        final McpHttpTransport transport;
        final PluginRegistry registry;
        final HttpServer llmServer;
        final LlmAiModelAdapter llmAdapter;
        final HttpClient client = HttpClient.newHttpClient();

        Harness() throws Exception {
            String allTools = "mcp.model.list,mcp.model.get,mcp.record.query,mcp.policy.get,"
                    + "mcp.policy.set,mcp.policy.suggest,mcp.ai.draft,mcp.ai.review,mcp.model.compile";
            rbac.grant("mcp-admin", allTools.split(","));
            rbac.grant("mcp-reviewer", "mcp.ai.review");
            rbac.grant("mcp-reader", "mcp.model.list", "mcp.record.query");

            List<StabilityStage> stages = List.of(
                    new TimeoutStage(500, TimeUnit.MILLISECONDS, 1),
                    BulkheadStage.perTenant(new BulkheadRegistry(16), 50, 2),
                    new RateLimitStage(1000, 3, 30_000, 3),
                    IdempotencyStage.byRequestId(4),
                    new AuditStage("mcp", auditSink, 5));
            pipeline = new StabilityPipeline(stages);
            governance = new PipelineMcpGovernance(rbac, pipeline, auditSink, outbox);

            llmServer = HttpServer.create(new java.net.InetSocketAddress(0), 0);
            llmServer.createContext("/v1/chat", exchange -> {
                exchange.getRequestBody().readAllBytes();
                byte[] body = ("{\"choices\":[{\"message\":{\"content\":"
                        + "\"{\\\"modelName\\\":\\\"Refund\\\",\\\"tenantScoped\\\":true,"
                        + "\\\"dataPermField\\\":\\\"owner_user_id\\\",\\\"expectedQps\\\":300,"
                        + "\\\"fields\\\":[{\\\"name\\\":\\\"id\\\",\\\"type\\\":\\\"LONG\\\",\\\"primaryKey\\\":true},"
                        + "{\\\"name\\\":\\\"owner_user_id\\\",\\\"type\\\":\\\"STRING\\\",\\\"nullable\\\":false},"
                        + "{\\\"name\\\":\\\"amount\\\",\\\"type\\\":\\\"DECIMAL\\\",\\\"nullable\\\":false}]}\"}}]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            llmServer.start();
            llmAdapter = new LlmAiModelAdapter(LlmAiModelAdapter.LlmConfig.of(
                    "http://127.0.0.1:" + llmServer.getAddress().getPort() + "/v1/chat",
                    "hyperflow-test-model", "key", 2000));

            server = McpServer.builtin(governance, planStore, policies,
                    new CrudRecordQueryAdapter(planStore, crudEngine), llmAdapter);
            transport = new McpHttpTransport(server,
                    new BearerTokenIdentityResolver(new HeaderTokenVerifier(jwt)),
                    new PipelineMcpTransportGuard(pipeline), governance, 64 * 1024);
            transport.start(0);

            registry = new PluginRegistry(new PluginManager(),
                    Set.of("spi.plugin:1", "spi.mcp:1", "spi.ai:1", "spi.metadata:1"));
            registry.register(server, Map.of("mode", "strict"), PluginDescriptor.of(
                    McpServer.PLUGIN_NAME, "2.0.0", "Apache-2.0",
                    Set.of("spi.mcp.tool:1"), Set.of("spi.plugin:1", "spi.mcp:1", "spi.ai:1")));
            registry.manager().startAll();
        }

        String token(Identity identity) {
            return jwt.issue(identity);
        }

        HttpResponse<String> post(String jsonRpc, Identity identity, String requestId) throws Exception {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("X-Data-Perm", "all")
                    .header("X-Column-Perm", "all")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonRpc));
            if (identity != null) {
                builder.header("Authorization", "Bearer " + token(identity));
            }
            if (requestId != null) {
                builder.header("X-Request-Id", requestId);
            }
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }

        Map<String, Object> tool(String name, Map<String, Object> args,
                                 Identity identity, String requestId) throws Exception {
            String rpc = JsonCodec.toJson(Map.of("jsonrpc", "2.0", "id", 1,
                    "method", "tools/call", "params", Map.of("name", name, "arguments", args)));
            HttpResponse<String> response = post(rpc, identity, requestId);
            assertEquals(200, response.statusCode(), response.body());
            return (Map<String, Object>) JsonCodec.parseObject(response.body()).get("result");
        }

        String base() {
            return "http://127.0.0.1:" + transport.port();
        }

        @Override
        public void close() {
            transport.stop();
            llmServer.stop(0);
        }
    }

    private static Identity identity(String userId, String role) {
        return new Identity(userId, "t1", Set.of(role), Set.of());
    }

    @Test
    void httpMcpJwtLlmAndPluginGovernanceEndToEnd() throws Exception {
        try (Harness h = new Harness()) {
            // 健康检查 + 插件市场生命周期
            HttpResponse<String> health = h.client.send(
                    HttpRequest.newBuilder(URI.create(h.base() + "/mcp/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"status\":\"UP\""));
            assertEquals("STARTED", h.registry.state(McpServer.PLUGIN_NAME));
            assertThrows(IllegalArgumentException.class, () -> h.registry.register(
                    new io.github.xiaoyi0424.hyperflow.spi.plugin.Plugin() {
                        @Override
                        public String name() {
                            return "bad-license-plugin";
                        }

                        @Override
                        public String version() {
                            return "1.0.0";
                        }
                    }, Map.of(), PluginDescriptor.of("bad-license-plugin", "1.0.0", "AGPL-3.0",
                            Set.of(), Set.of("spi.plugin:1"))));

            Identity admin = identity("alice", "mcp-admin");
            Identity reviewer = identity("bob", "mcp-reviewer");
            Identity reader = identity("carol", "mcp-reader");

            // 未认证请求 401 且审计
            HttpResponse<String> unauth = h.post(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}", null, "u-1");
            assertEquals(401, unauth.statusCode());
            assertTrue(h.auditSink.events().stream().anyMatch(e -> "MCP_TRANSPORT_UNAUTHORIZED".equals(e.get("kind"))));

            HttpResponse<String> init = h.post(
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\"}", admin, "init-1");
            assertEquals(200, init.statusCode());
            assertTrue(init.body().contains("2024-11-05"));

            String listRpc = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}";
            HttpResponse<String> readerTools = h.post(listRpc, reader, "list-reader");
            assertTrue(readerTools.body().contains("record.query"));
            assertFalse(readerTools.body().contains("policy.set"));
            assertFalse(readerTools.body().contains("ai.draft"));

            // 种子数据：alice 与 bob 各一条，含敏感列
            ExecutionPlan orderPlan = new ModelCompiler().compile(new ModelDef("Order", 1, true,
                    "owner_user_id", 0, List.of(
                            FieldDef.pk("id", FieldType.LONG),
                            FieldDef.of("tenant_id", FieldType.STRING).required(),
                            FieldDef.of("owner_user_id", FieldType.STRING).required(),
                            FieldDef.of("amount", FieldType.DECIMAL).required(),
                            FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
            h.planStore.put(orderPlan);
            BizContext alice = BizContext.of("t1", "alice", "", "seed-1");
            BizContext bob = BizContext.of("t1", "bob", "", "seed-2");
            h.crudEngine.create(orderPlan, Map.of("id", 1L, "owner_user_id", "alice",
                    "amount", 10, "internal_note", "private-alice"), alice);
            h.crudEngine.create(orderPlan, Map.of("id", 2L, "owner_user_id", "bob",
                    "amount", 20, "internal_note", "private-bob"), bob);

            // HTTP 客户端伪造权限头无效：只能看到自身数据且敏感列隐藏
            Map<String, Object> query = h.tool("record.query", Map.of("model", "Order"),
                    admin, "query-1");
            assertFalse((Boolean) query.get("isError"), JsonCodec.toJson(query));
            String json = JsonCodec.toJson(query);
            assertTrue(json.contains("\"owner_user_id\":\"alice\""), "调用者可见自身记录");
            assertFalse(json.contains("\"owner_user_id\":\"bob\""), "HTTP MCP 不得越权读取他人数据");
            assertFalse(json.contains("private-alice") || json.contains("private-bob")
                    || json.contains("internal_note"), "客户端伪造列权限头无效，敏感列默认隐藏");

            // LLM 生成草案 → 人工 review → 编译生效
            Map<String, Object> draft = h.tool("ai.draft",
                    Map.of("requirement", "请生成一个退款模块"), admin, "draft-1");
            assertFalse((Boolean) draft.get("isError"), JsonCodec.toJson(draft));
            Map<String, Object> draftContent = (Map<String, Object>) draft.get("structuredContent");
            assertEquals("PENDING_REVIEW", draftContent.get("status"));
            assertFalse(h.llmAdapter.lastCallDegraded(), "LLM 正常响应应被使用");
            String draftId = String.valueOf(draftContent.get("draftId"));

            Map<String, Object> early = h.tool("model.compile", Map.of("draftId", draftId),
                    admin, "compile-early");
            assertTrue(JsonCodec.toJson(early).contains("AI.DRAFT_NOT_APPROVED"));

            Map<String, Object> reviewed = h.tool("ai.review",
                    Map.of("draftId", draftId, "decision", "APPROVE"), reviewer, "review-1");
            assertEquals("APPROVED", ((Map<?, ?>) reviewed.get("structuredContent")).get("status"));
            Map<String, Object> compiled = h.tool("model.compile", Map.of("draftId", draftId),
                    admin, "compile-ok");
            assertFalse((Boolean) compiled.get("isError"));
            assertTrue(h.planStore.latest("Refund").isPresent(), "LLM 草案经审批后进入执行计划");

            // 幂等：相同 X-Request-Id 重复调用只写一次 Outbox
            int before = h.outbox.pendingSize();
            Map<String, Object> idempotentRpc = Map.of("jsonrpc", "2.0", "id", 9,
                    "method", "tools/call", "params", Map.of("name", "model.list", "arguments", Map.of()));
            String rpc = JsonCodec.toJson(idempotentRpc);
            HttpResponse<String> firstReq = h.post(rpc, admin, "fixed-req");
            HttpResponse<String> replayReq = h.post(rpc, admin, "fixed-req");
            assertEquals(200, firstReq.statusCode(), firstReq.body());
            assertEquals(200, replayReq.statusCode(), replayReq.body());
            assertEquals(before + 1, h.outbox.pendingSize(), "幂等重放不重复投递 Outbox");

            // LLM 不可用降级：结构化需求走确定性草案，自然语言需求拒绝产出空草案
            h.llmServer.stop(0);
            Map<String, Object> degraded = h.tool("ai.draft",
                    Map.of("requirement", REQUIREMENT), admin, "draft-degraded");
            assertFalse((Boolean) degraded.get("isError"));
            assertTrue(h.llmAdapter.lastCallDegraded());
            assertEquals("PENDING_REVIEW",
                    ((Map<?, ?>) degraded.get("structuredContent")).get("status"));

            Map<String, Object> rejected = h.tool("ai.draft",
                    Map.of("requirement", "自然语言需求但模型已宕机"), admin, "draft-rejected");
            assertEquals(Boolean.TRUE, rejected.get("isError"));
            assertTrue(JsonCodec.toJson(rejected).contains("AI.INVALID_REQUIREMENT"));

            assertTrue(h.auditSink.events().stream().anyMatch(e -> "MCP_EXECUTED".equals(e.get("kind"))));
            assertTrue(h.outbox.pendingSize() > 0);
        }
    }

    @Test
    void llmTimeoutIsBounded() throws Exception {
        HttpServer slow = HttpServer.create(new java.net.InetSocketAddress(0), 0);
        slow.createContext("/slow", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"content\":\"{}\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        slow.start();
        try {
            LlmAiModelAdapter adapter = new LlmAiModelAdapter(LlmAiModelAdapter.LlmConfig.of(
                    "http://127.0.0.1:" + slow.getAddress().getPort() + "/slow",
                    "slow-model", "", 100));
            long start = System.nanoTime();
            String out = adapter.generate("model: Refund\nfields: id:LONG:pk");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(adapter.lastCallDegraded());
            assertTrue(elapsedMs < 450, "LLM 超时预算必须生效，实际 " + elapsedMs + "ms");
            assertTrue(out.contains("\"modelName\":\"Refund\""));
        } finally {
            slow.stop(0);
        }
    }
}
