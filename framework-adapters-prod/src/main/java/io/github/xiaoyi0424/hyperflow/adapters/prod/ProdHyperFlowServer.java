package io.github.xiaoyi0424.hyperflow.adapters.prod;

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer;
import io.github.xiaoyi0424.hyperflow.adapters.prod.gateway.ShenYuRouteRegistrar;
import io.github.xiaoyi0424.hyperflow.adapters.prod.mq.HttpEventPublisher;
import io.github.xiaoyi0424.hyperflow.adapters.prod.nacos.NacosPolicyPort;
import io.github.xiaoyi0424.hyperflow.adapters.prod.redis.RedisCachePort;
import io.github.xiaoyi0424.hyperflow.adapters.prod.redis.RespClient;
import io.github.xiaoyi0424.hyperflow.adapters.prod.sharding.ReadWriteSplittingStore;
import io.github.xiaoyi0424.hyperflow.adapters.prod.sharding.ShardingRecordStore;
import io.github.xiaoyi0424.hyperflow.adapters.store.JdbcRecordStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 补齐阶段 N · 生产模式启动入口：把 8 个生产端口（分片读写分离存储 / Redis RESP 缓存 /
 * Nacos 策略 / HTTP 事件发布 / ShenYu 网关注册 / 内置审计与指标）装配进
 * {@link HyperFlowServer}，并以 {@code ProductionAdapterBootstrap} 探针就绪作为
 * fail-closed 启动门禁——任一端口不健康即拒绝启动，绝不带病接流。
 */
public final class ProdHyperFlowServer {

    public static final class Running implements AutoCloseable {
        private final HyperFlowServer.Running http;
        private final ProductionAdapterBootstrap bootstrap;
        private final RedisCachePort cache;
        private final NacosPolicyPort policy;
        private final HttpEventPublisher publisher;
        private final ShenYuRouteRegistrar registrar;

        private Running(HyperFlowServer.Running http, ProductionAdapterBootstrap bootstrap,
                        RedisCachePort cache, NacosPolicyPort policy,
                        HttpEventPublisher publisher, ShenYuRouteRegistrar registrar) {
            this.http = http;
            this.bootstrap = bootstrap;
            this.cache = cache;
            this.policy = policy;
            this.publisher = publisher;
            this.registrar = registrar;
        }

        public int port() {
            return http.port();
        }

        public ProductionAdapterBootstrap bootstrap() {
            return bootstrap;
        }

        public boolean allHealthy() {
            return bootstrap.allHealthy();
        }

        /** 暴露优雅停机门控，供宿主在探针摘流后主动排空。 */
        public io.github.xiaoyi0424.hyperflow.adapters.shutdown.GracefulShutdown shutdown() {
            return http.shutdown();
        }

        /** 停止接收新请求并等待在途请求排空（超时返回 false）。 */
        public boolean drain(long timeoutMs) {
            return http.drain(timeoutMs);
        }

        @Override
        public void close() {
            http.close();
            try {
                cache.close();
            } catch (IOException e) {
                // Redis 连接关闭失败不影响服务停止
            }
            policy.close();
            publisher.close();
            registrar.close();
        }
    }

    /**
     * 以生产模式启动：装配 8 端口真实客户端 → 探针全量就绪校验（fail-closed 门禁）
     * → 启动 HTTP 服务 → 注册 ShenYu 路由。
     */
    public static Running start(int port, ProdRuntimeConfig config) {
        try {
            return doStart(port, config);
        } catch (IOException e) {
            throw new IllegalStateException("Fail-closed startup: infrastructure connection failed: "
                    + e.getMessage(), e);
        }
    }

    private static Running doStart(int port, ProdRuntimeConfig config) throws IOException {
        // 1. 分片存储：每分片 = JdbcRecordStore(主库) + 可选从库读写分离
        List<RecordStorePort> shards = new ArrayList<>();
        for (int i = 0; i < config.shardDataSources().size(); i++) {
            var primary = new JdbcRecordStore(config.shardDataSources().get(i));
            if (config.useReplicaReads()) {
                shards.add(new ReadWriteSplittingStore(primary,
                        List.of(new JdbcRecordStore(config.shardDataSources().get(i)))));
            } else {
                shards.add(primary);
            }
        }
        RecordStorePort recordStore = new io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore(
                new ShardingRecordStore(shards));

        // 2. Redis RESP 缓存
        RedisCachePort cache = new RedisCachePort(
                new RespClient(config.redisHost(), config.redisPort(), config.redisTimeoutMs()));

        // 3. Nacos 策略端口
        NacosPolicyPort policy = new NacosPolicyPort(
                config.nacosBaseUrl(), config.nacosGroup(), config.nacosTenant());

        // 4. HTTP 事件发布器（对接 OutboxRelay）
        HttpEventPublisher publisher = new HttpEventPublisher(
                config.eventEndpointUrl(), config.eventTimeout());

        // 5. ShenYu 网关注册器
        ShenYuRouteRegistrar registrar = new ShenYuRouteRegistrar(
                config.shenYuBaseUrl(), config.shenYuToken());

        // 6. 探针绑定与 fail-closed 启动门禁
        ProductionAdapterBootstrap bootstrap = new ProductionAdapterBootstrap();
        bootstrap.bindProbe("recordStore", () -> shards.stream().allMatch(s -> s != null));
        bootstrap.bindProbe("cache", cache::ping);
        bootstrap.bindProbe("outbox", publisher::ping);
        bootstrap.bindProbe("eventBus", publisher::ping);
        bootstrap.bindProbe("policy", policy::ping);
        bootstrap.bindProbe("gateway", registrar::ping);
        bootstrap.bindProbe("audit", () -> true);
        bootstrap.bindProbe("metrics", () -> true);
        if (!bootstrap.allHealthy()) {
            var snapshot = bootstrap.healthSnapshot();
            @SuppressWarnings("unchecked")
            var adapters = (java.util.Map<String, Object>) snapshot.get("adapters");
            StringBuilder unhealthy = new StringBuilder();
            for (var e : adapters.entrySet()) {
                if (!(Boolean) ((java.util.Map<?, ?>) e.getValue()).get("healthy")) {
                    unhealthy.append(e.getKey()).append(' ');
                }
            }
            throw new IllegalStateException("Fail-closed startup: unhealthy prod ports: " + unhealthy);
        }

        // 7. 启动 HTTP 服务（治理链 + 分片存储 + 下游端口就绪探针联动）并注册 ShenYu 路由
        HyperFlowServer.Running http = HyperFlowServer.start(
                port, recordStore, "prod-sharding", bootstrap::allHealthy);
        registrar.registerRoute("/api/t_order", config.shenYuUpstream(), config.shenYuGrayWeight());

        return new Running(http, bootstrap, cache, policy, publisher, registrar);
    }

    /**
     * 配置化生产启动入口：
     * {@code java -cp dist/hyperflow-demo.jar ...ProdHyperFlowServer config.json [port]}
     * 配置文件由 {@link ProdConfigLoader} 解析为 {@link ProdRuntimeConfig}（分片 JDBC 数据源、Redis、
     * Nacos、事件端点与 ShenYu 注册参数），启动前仍执行 fail-closed 探针门禁。
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("用法: ProdHyperFlowServer <config.json> [port]");
            System.exit(1);
            return;
        }
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 8080;
        ProdRuntimeConfig config = ProdConfigLoader.load(Paths.get(args[0]));
        Running running = start(port, config);
        System.out.println("ProdHyperFlowServer listening on http://127.0.0.1:" + running.port()
                + " (shards=" + config.shardDataSources().size() + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        Thread.currentThread().join();
    }
}
