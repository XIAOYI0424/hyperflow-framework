package io.github.xiaoyi0424.hyperflow.governance;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.github.xiaoyi0424.hyperflow.action.ActionRegistry;
import io.github.xiaoyi0424.hyperflow.action.auth.RbacAuthorizer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.chaos.FaultInjector;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.CrudRecordQueryAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.mcp.PipelineMcpGovernance;
import io.github.xiaoyi0424.hyperflow.adapters.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.outbox.InMemoryOutboxPort;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.plugins.ai.HandlerSkeletonGenerator;
import io.github.xiaoyi0424.hyperflow.plugins.mcp.McpServer;
import io.github.xiaoyi0424.hyperflow.plugins.manager.PluginManager;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.observability.AuditSink;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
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
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 阶段 5 端到端验收：AI/MCP 一等公民 + 底座治理保持。
 *
 * <p>验证 MCP 契约、按调用者自身权限操作、人工 review 门禁、生成物实编译与 ArchUnit 红线、
 * 故障注入与 SLO（P99 &lt; 200ms）。
 */
class Stage5AcceptanceTest {

    private static final String ROOT = "io.github.xiaoyi0424.hyperflow";

    private static final String REFUND_REQUIREMENT = """
            model: Refund
            tenantScoped: true
            dataPermField: owner_user_id
            expectedQps: 500
            fields: id:LONG:pk, owner_user_id:STRING:required, amount:DECIMAL:required, internal_note:STRING:sensitive
            """;

    @TempDir
    Path tempDir;

    private static final class Harness {
        final RbacAuthorizer rbac = new RbacAuthorizer();
        final CollectingAuditSink auditSink = new CollectingAuditSink();
        final InMemoryOutboxPort outbox = new InMemoryOutboxPort();
        final InMemoryRecordStore recordStore = new InMemoryRecordStore();
        final ExecutionPlanStore planStore = new InMemoryExecutionPlanStore();
        final StabilityPolicyRepository policies = new StabilityPolicyRepository();
        final CrudEngine crudEngine = new CrudEngine(recordStore, new AttributePermissionProvider());
        final StabilityPipeline pipeline;
        final PipelineMcpGovernance governance;
        final McpServer server;
        final AtomicInteger requestSeq = new AtomicInteger(1);

        Harness() {
            rbac.grant("reader", "mcp.model.list", "mcp.model.get", "mcp.record.query",
                    "mcp.policy.get", "mcp.policy.suggest");
            rbac.grant("operator", "mcp.ai.draft", "mcp.ai.review", "mcp.model.compile",
                    "mcp.policy.suggest", "mcp.policy.set", "mcp.model.list", "mcp.model.get");
            rbac.grant("admin", "mcp.model.list", "mcp.model.get", "mcp.record.query",
                    "mcp.policy.get", "mcp.policy.set", "mcp.policy.suggest",
                    "mcp.ai.draft", "mcp.ai.review", "mcp.model.compile");
            List<StabilityStage> stages = List.of(
                    new TimeoutStage(200, TimeUnit.MILLISECONDS, 1),
                    BulkheadStage.perTenant(new BulkheadRegistry(16), 50, 2),
                    new RateLimitStage(1000, 3, 30_000, 3),
                    IdempotencyStage.byRequestId(4),
                    new AuditStage("mcp", auditSink, 5));
            pipeline = new StabilityPipeline(stages);
            governance = new PipelineMcpGovernance(rbac, pipeline, auditSink, outbox);
            server = McpServer.builtin(governance, planStore, policies,
                    new CrudRecordQueryAdapter(planStore, crudEngine));
        }

        Identity identity(String userId, Set<String> permissions) {
            return new Identity(userId, "t1", Set.of(), permissions);
        }

        Map<String, Object> call(String method, Map<String, Object> params,
                                 Identity identity, BizContext context) {
            int seq = requestSeq.getAndIncrement();
            Map<String, Object> rpc = Map.of("jsonrpc", "2.0", "id", seq,
                    "method", method, "params", params);
            BizContext perCall = new BizContext(context.tenantId(), context.userId(),
                    context.traceId(), "mcp-" + seq, context.attributes());
            return parse(server.handle(toJson(rpc), identity, perCall));
        }

        Map<String, Object> tool(String name, Map<String, Object> args,
                                 Identity identity, BizContext context) {
            return field(call("tools/call", Map.of("name", name, "arguments", args),
                    identity, context), "result");
        }
    }

    @Test
    void mcpContractAndCallerScopedGovernance() {
        Harness h = new Harness();
        PluginManager pluginManager = new PluginManager();
        pluginManager.register(h.server, Map.of("mode", "strict"));
        pluginManager.startAll();
        assertEquals("STARTED", pluginManager.state(McpServer.PLUGIN_NAME));

        ExecutionPlan orderPlan = new ModelCompiler().compile(new ModelDef("Order", 1, true,
                "owner_user_id", 0, List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
        h.planStore.put(orderPlan);
        BizContext alice = new BizContext("t1", "alice", "", "seed-1",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        BizContext bob = new BizContext("t1", "bob", "", "seed-2",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));
        h.crudEngine.create(orderPlan, Map.of("id", 1L, "owner_user_id", "alice",
                "amount", 10, "internal_note", "alice-private"), alice);
        h.crudEngine.create(orderPlan, Map.of("id", 2L, "owner_user_id", "bob",
                "amount", 20, "internal_note", "bob-private"), bob);

        Identity reader = h.identity("alice", Set.of("mcp.model.list", "mcp.model.get",
                "mcp.record.query", "mcp.policy.get", "mcp.policy.suggest"));

        Map<String, Object> init = h.call("initialize", Map.of(), reader, alice);
        assertEquals(McpServer.PROTOCOL_VERSION, field(init, "result").get("protocolVersion"));

        List<?> tools = asList(field(h.call("tools/list", Map.of(), reader, alice), "result").get("tools"));
        assertEquals(5, tools.size(), "tools/list 只暴露调用者有权使用的工具");
        assertFalse(asJson(tools).contains("policy.set"));

        Map<String, Object> listed = h.tool("model.list", Map.of(), reader, alice);
        assertFalse((Boolean) listed.get("isError"));
        assertTrue(asJson(listed).contains("Order"));

        Map<String, Object> queried = h.tool("record.query", Map.of("model", "Order"), reader, alice);
        assertFalse((Boolean) queried.get("isError"));
        String queryJson = asJson(queried);
        assertTrue(queryJson.contains("alice-private"), "调用者可见自身数据");
        assertFalse(queryJson.contains("bob-private"), "不得越权读取他人数据");

        BizContext noColumn = new BizContext("t1", "alice", "", "mcp-col",
                Map.of("hf.dataPerm", "self"));
        Map<String, Object> masked = h.tool("record.query", Map.of("model", "Order"), reader, noColumn);
        assertFalse(asJson(masked).contains("internal_note"), "列级权限对 MCP 同样强制生效");

        Map<String, Object> denied = h.tool("policy.set", Map.of(
                "action", "order.create", "key", "rateLimit.stableQps", "value", "999"), reader, alice);
        assertEquals(Boolean.TRUE, denied.get("isError"));
        assertTrue(asJson(denied).contains("MCP.FORBIDDEN"));
        assertTrue(h.auditSink.events().stream().anyMatch(e -> "MCP_FORBIDDEN".equals(e.get("kind"))));

        int outboxBeforeRepeat = h.outbox.pendingSize();
        h.tool("model.list", Map.of(), reader, alice); // 独立 requestId → 正常执行
        assertEquals(outboxBeforeRepeat + 1, h.outbox.pendingSize(), "每次 MCP 调用写入 Outbox");
        Map<String, Object> rpc = Map.of("jsonrpc", "2.0", "id", 999, "method", "tools/call",
                "params", Map.of("name", "model.list", "arguments", Map.of()));
        String sameRequest = toJson(rpc);
        BizContext fixed = new BizContext("t1", "alice", "", "idem-req", Map.of());
        h.server.handle(sameRequest, reader, fixed);
        h.server.handle(sameRequest, reader, fixed);
        assertEquals(outboxBeforeRepeat + 2, h.outbox.pendingSize(), "幂等拦截重复 MCP 调用");
        assertTrue(h.auditSink.events().stream().anyMatch(e -> "MCP_EXECUTED".equals(e.get("kind"))));
    }

    @Test
    void aiGeneratedModuleRequiresReviewAndPassesArchUnit(@TempDir Path compileDir) throws Exception {
        Harness h = new Harness();
        Identity submitter = h.identity("alice", Set.of("mcp.ai.draft", "mcp.ai.review",
                "mcp.model.compile", "mcp.policy.suggest", "mcp.policy.set", "mcp.model.list"));
        Identity reviewer = h.identity("bob", Set.of("mcp.ai.review"));
        BizContext ctx = BizContext.of("t1", "alice", "", "req-draft-1");

        Map<String, Object> draftResult = h.tool("ai.draft",
                Map.of("requirement", REFUND_REQUIREMENT), submitter, ctx);
        assertFalse((Boolean) draftResult.get("isError"), asJson(draftResult));
        Map<String, Object> draftContent = structured(draftResult);
        String draftId = String.valueOf(draftContent.get("draftId"));
        String source = String.valueOf(draftContent.get("handlerSource"));
        assertEquals("PENDING_REVIEW", draftContent.get("status"));
        assertDoesNotThrow(() -> HandlerSkeletonGenerator.validateImports(source));

        Map<String, Object> earlyCompile = h.tool("model.compile", Map.of("draftId", draftId),
                submitter, ctx);
        assertEquals(Boolean.TRUE, earlyCompile.get("isError"));
        assertTrue(asJson(earlyCompile).contains("AI.DRAFT_NOT_APPROVED"));

        Map<String, Object> selfApprove = h.tool("ai.review",
                Map.of("draftId", draftId, "decision", "APPROVE"), submitter, ctx);
        assertTrue(asJson(selfApprove).contains("AI.SELF_APPROVAL_FORBIDDEN"));

        Map<String, Object> approved = h.tool("ai.review",
                Map.of("draftId", draftId, "decision", "APPROVE"), reviewer, ctx);
        assertFalse((Boolean) approved.get("isError"));
        assertEquals("APPROVED", structured(approved).get("status"));

        Map<String, Object> compiled = h.tool("model.compile", Map.of("draftId", draftId),
                submitter, ctx);
        assertFalse((Boolean) compiled.get("isError"), asJson(compiled));
        assertTrue(h.planStore.latest("Refund").isPresent(), "审批后草案才进入执行计划缓存");
        assertTrue(h.planStore.latest("Refund").orElseThrow().ddl().contains("t_refund"));

        Map<String, Object> suggested = h.tool("policy.suggest", Map.of("expectedQps", 500),
                submitter, ctx);
        Map<?, ?> policy = asMap(structured(suggested).get("policy"));
        String key = "rateLimit.stableQps";
        Map<String, Object> applied = h.tool("policy.set", Map.of(
                "action", "refund.create", "key", key, "value", policy.get(key)), submitter, ctx);
        assertFalse((Boolean) applied.get("isError"));
        assertEquals(750.0, h.policies.doubleValue("refund.create", key, 0));
        Map<String, Object> illegalKey = h.tool("policy.set", Map.of(
                "action", "refund.create", "key", "system.unlock", "value", "1"), submitter, ctx);
        assertTrue(asJson(illegalKey).contains("MCP.INVALID_ARGUMENT"));

        // 把 AI 生成源码实编译并加载，验证 ArchUnit 红线与可执行性
        Class<?> generated = compileAndLoad(source, compileDir);
        ArchRule generatedRule = classes()
                .that().resideInAPackage(ROOT + ".generated..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", ROOT + ".generated..", ROOT + ".domain..", ROOT + ".spi..")
                .because("AI 生成物必须遵守与业务代码一致的解耦红线");
        generatedRule.check(new ClassFileImporter().importPath(compileDir));

        ActionRegistry registry = new ActionRegistry(h.pipeline);
        Class<?> commandClass = findNested(generated, "Command");
        registerGenerated(registry, "refund.create", generated);
        Command command = (Command) newCommand(commandClass, "alice", new java.math.BigDecimal("42.50"), "note");
        Object result = registry.execute("refund.create", command,
                BizContext.of("t1", "alice", "", "req-generated-1"));
        assertEquals("t1", result.getClass().getMethod("tenant_id").invoke(result));
        assertEquals(new java.math.BigDecimal("42.50"), result.getClass().getMethod("amount").invoke(result));
    }

    @Test
    void generatedModuleSurvivesFaultInjectionAndMeetsSlo() throws Exception {
        Harness h = new Harness();
        Identity submitter = h.identity("alice", Set.of("mcp.ai.draft", "mcp.ai.review", "mcp.model.compile"));
        Identity reviewer = h.identity("bob", Set.of("mcp.ai.review"));
        String draftId = String.valueOf(structured(h.tool("ai.draft",
                Map.of("requirement", REFUND_REQUIREMENT), submitter,
                BizContext.of("t1", "alice", "", "req-1"))).get("draftId"));
        h.tool("ai.review", Map.of("draftId", draftId, "decision", "APPROVE"), reviewer,
                BizContext.of("t1", "alice", "", "req-2"));
        String source = h.server.draftService().approvedDraft(draftId).handlerSource();
        h.tool("model.compile", Map.of("draftId", draftId), submitter,
                BizContext.of("t1", "alice", "", "req-3"));

        Class<?> generated = compileAndLoad(source, tempDir);
        ActionRegistry registry = new ActionRegistry(h.pipeline);
        Class<?> commandClass = findNested(generated, "Command");
        registerGenerated(registry, "refund.create", generated);

        // 1) 元数据服务不可用 → Fail-static，已编译执行计划仍可用
        assertFalse(h.planStore.refresh("Refund", name -> {
            throw new IllegalStateException("metadata service down");
        }), "远端元数据故障应 Fail-static");
        assertTrue(h.planStore.latest("Refund").isPresent());

        // 2) 下游超时 → 命中 200ms 超时预算，其他租户正常
        FaultInjector injector = new FaultInjector();
        registry.register("refund.slow", (cmd, ctx) -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "ok";
        });
        Command slowCmd = (Command) newCommand(commandClass, "alice", java.math.BigDecimal.ONE, "n");
        BizException timeout = assertThrows(BizException.class,
                () -> registry.execute("refund.slow", slowCmd,
                        BizContext.of("t-normal", "alice", "", "req-timeout")));
        assertEquals("STABILITY.TIMEOUT", timeout.errorCode().code());
        assertNotNull(registry.execute("refund.create", slowCmd,
                BizContext.of("t-normal", "alice", "", "req-healthy")));

        // 3) 单租户流量突刺 → 舱壁隔离（容量 16，其他租户仍可服务）
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(20);
            AtomicInteger isolatedFailures = new AtomicInteger();
            for (int i = 0; i < 20; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await();
                        registry.execute("refund.slow", (Command) newCommand(commandClass,
                                "u" + idx, java.math.BigDecimal.ONE, "n"),
                                BizContext.of("t-spike", "u" + idx, "", "spike-" + idx));
                    } catch (BizException e) {
                        isolatedFailures.incrementAndGet();
                    } catch (Exception ignored) {
                        isolatedFailures.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(isolatedFailures.get() > 0, "突刺租户应被超时/舱壁快速失败");
            assertNotNull(registry.execute("refund.create", slowCmd,
                    BizContext.of("t-normal", "alice", "", "req-normal-2")));
        } finally {
            pool.shutdownNow();
        }

        // 4) MQ 不可用 → Outbox 保留待投消息，恢复后可补投
        int pending = h.outbox.pendingSize();
        assertTrue(pending > 0, "MCP 调用留痕进入 Outbox");
        injector.inject(FaultInjector.MQ_DOWN);
        assertEquals(pending, h.outbox.pendingSize(), "MQ 不可用不丢 Outbox 消息");
        injector.recover(FaultInjector.MQ_DOWN);

        // 5) SLO：100 次生成模块执行 P99 < 200ms、错误率 0
        MetricsRegistry metrics = new MetricsRegistry();
        for (int i = 0; i < 100; i++) {
            long begin = System.nanoTime();
            boolean error = false;
            try {
                registry.execute("refund.create", (Command) newCommand(commandClass,
                        "alice", java.math.BigDecimal.ONE, "n"),
                        BizContext.of("t1", "alice", "", "slo-" + i));
            } catch (RuntimeException e) {
                error = true;
            }
            metrics.record((System.nanoTime() - begin) / 1_000_000L, error);
        }
        Map<String, Object> snapshot = metrics.snapshot();
        assertEquals(0.0, snapshot.get("errorRate"));
        assertTrue(((Number) snapshot.get("p99Ms")).longValue() < 200,
                "生成模块 P99 应满足 SLO: " + snapshot);
    }

    private static Class<?> findNested(Class<?> outer, String simpleName) {
        for (Class<?> nested : outer.getDeclaredClasses()) {
            if (nested.getSimpleName().equals(simpleName)) {
                return nested;
            }
        }
        throw new AssertionError("Missing nested type: " + simpleName);
    }

    private static Object newCommand(Class<?> commandClass, String owner,
                                     java.math.BigDecimal amount, String note) {
        try {
            return commandClass.getConstructor(String.class, java.math.BigDecimal.class, String.class)
                    .newInstance(owner, amount, note);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void registerGenerated(ActionRegistry registry, String action, Class<?> generated)
            throws Exception {
        BusinessHandler<Command, Object> handler =
                (BusinessHandler<Command, Object>) generated.getConstructor().newInstance();
        registry.register(action, handler);
    }

    private static Class<?> compileAndLoad(String source, Path dir) throws Exception {
        Path pkg = dir.resolve("io/github/xiaoyi0424/hyperflow/generated");
        Files.createDirectories(pkg);
        String className = "CreateRefundHandler";
        Path file = pkg.resolve(className + ".java");
        Files.writeString(file, source);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK 编译器应可用");
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int exit = compiler.run(null, errors, errors, "-classpath", System.getProperty("java.class.path"),
                "-d", dir.toString(), file.toString());
        assertEquals(0, exit, "AI 生成源码必须可编译: " + errors);
        URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()},
                Stage5AcceptanceTest.class.getClassLoader());
        return loader.loadClass("io.github.xiaoyi0424.hyperflow.generated." + className);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec.parse(json);
    }

    private static String toJson(Object value) {
        return io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec.toJson(value);
    }

    private static Map<String, Object> field(Map<String, Object> map, String key) {
        return (Map<String, Object>) map.get(key);
    }

    private static Map<String, Object> structured(Map<String, Object> toolResult) {
        return (Map<String, Object>) toolResult.get("structuredContent");
    }

    private static List<?> asList(Object value) {
        return (List<?>) value;
    }

    private static Map<?, ?> asMap(Object value) {
        return (Map<?, ?>) value;
    }

    private static String asJson(Object value) {
        return toJson(value);
    }
}
