package io.github.xiaoyi0424.hyperflow.adapters.http;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.adapters.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.adapters.observability.TraceRecorder;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.CollectingAuditSink;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.audit.AuditStage;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadRegistry;
import io.github.xiaoyi0424.hyperflow.stability.bulkhead.BulkheadStage;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import io.github.xiaoyi0424.hyperflow.stability.timeout.TimeoutStage;
import io.github.xiaoyi0424.hyperflow.stability.trace.TraceStage;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 补齐阶段 B · 可启动服务入口：纯 JDK HttpServer 暴露 Entity CRUD + OpenAPI + /metrics，
 * 存储使用 {@link FileRecordStore} 文件持久化（重启不丢），并挂载超时/舱壁/幂等/追踪/审计/
 * 指标/脱敏等治理内核。
 *
 * <pre>
 * java -cp ... HyperFlowServer [port] [dataDir]
 * </pre>
 */
public final class HyperFlowServer {

    public static final class Running implements AutoCloseable {
        private final HttpServer server;
        private final int port;

        private Running(HttpServer server, int port) {
            this.server = server;
            this.port = port;
        }

        public int port() {
            return port;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** 构建示例模型 Order：多租户 + 行级权限字段 + 敏感字段。 */
    public static ModelDef orderModel() {
        return new ModelDef("Order", 1, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("status", FieldType.STRING).withIndex(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive()));
    }

    /** 启动服务；port=0 表示随机端口。 */
    public static Running start(int port, Path dataDir) throws IOException {
        ExecutionPlan plan = new ModelCompiler().compile(orderModel());
        FileRecordStore store = new FileRecordStore(dataDir);
        DataMaskingPolicy masker = new DataMaskingPolicy(
                Map.of("internal_note", DataMaskingPolicy.DataLevel.SECRET));
        CrudEngine engine = new CrudEngine(store, new AttributePermissionProvider(), masker);
        TraceRecorder tracer = new TraceRecorder();
        MetricsRegistry metrics = new MetricsRegistry();
        List<StabilityStage> stages = List.of(
                new TimeoutStage(2, TimeUnit.SECONDS, 1),
                BulkheadStage.perTenant(new BulkheadRegistry(16), 100, 2),
                new TraceStage(tracer, 3),
                IdempotencyStage.byRequestId(4),
                new AuditStage("order.crud", new CollectingAuditSink(), 5));
        CrudHttpAdapter adapter = new CrudHttpAdapter(new InMemoryExecutionPlanStore(), engine, stages)
                .withMetrics(metrics)
                .withTracer(tracer);
        adapter.register(plan);
        HttpServer server = adapter.start(port);
        return new Running(server, server.getAddress().getPort());
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path dataDir = Paths.get(args.length > 1 ? args[1] : "data/hyperflow");
        Running running = start(port, dataDir);
        System.out.println("HyperFlow server listening on http://127.0.0.1:" + running.port()
                + " (dataDir=" + dataDir.toAbsolutePath() + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        Thread.currentThread().join();
    }
}
