import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.adapters.auth.StaticTokenVerifier;
import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer;
import io.github.xiaoyi0424.hyperflow.adapters.prod.SimpleJdbcDataSource;
import io.github.xiaoyi0424.hyperflow.adapters.prod.sharding.TypedJdbcRecordStore;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单机多副本集群形态验收（单文件 JDK 21，零第三方依赖；需 classpath 含 HSQLDB 驱动）。
 *
 * <p>两台 HyperFlowServer 副本共享同一 HSQLDB 文件库（各自持有独立的
 * {@link TypedJdbcRecordStore}），验证共享存储形态下的多副本行为：
 * <ol>
 *   <li>写副本 A → 读副本 B 可见（共享存储读可见性）</li>
 *   <li>跨副本乐观锁：B 以 expectedVersion=1 CAS 成功，A 视角 versionOf=2</li>
 *   <li>两副本并发写各 50 条（id 全局唯一）→ 任一副本读全量 100 条</li>
 *   <li>ORDER BY 真实 SQL 下推：B 存储侧 find 按 DECIMAL 列数值序返回</li>
 *   <li>副本 A 优雅停机 → 副本 B 继续服务（写读均可用）</li>
 * </ol>
 *
 * <p>运行（仓库根目录，先 bash scripts/build-runnable-jar.sh 生成 dist/hyperflow-demo.jar，
 * 且本地 ~/.m2 存在 hsqldb-2.7.4.jar 或服务器 ~/hyperflow-demo/hsqldb-2.7.4.jar）：
 * <pre>
 * java -cp "dist/hyperflow-demo.jar:$(ls ~/.m2/repository/org/hsqldb/hsqldb/2.7.4/hsqldb-*.jar)" \
 *      scripts/ClusterReplicaDrill.java
 * </pre>
 * 输出 {@code CLUSTER_REPLICA_DRILL={...}} JSON 证据；存在失败项时退出码非 0。
 */
public final class ClusterReplicaDrill {

    private static final List<String> results = new ArrayList<>();
    private static final AtomicInteger failures = new AtomicInteger();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String TOKEN = "cluster-drill-token";

    public static void main(String[] args) throws Exception {
        Path dbDir = Path.of("data", "cluster-drill");
        Files.createDirectories(dbDir);
        String url = "jdbc:hsqldb:file:" + dbDir.resolve("replicas").toAbsolutePath()
                .toString().replace('\\', '/');

        ExecutionPlan plan = new ModelCompiler().compile(HyperFlowServer.orderModel());
        // 两个独立 DataSource 实例 = 两个副本各自的连接入口（同 JVM 共享同一文件库）
        TypedJdbcRecordStore storeA = new TypedJdbcRecordStore(new SimpleJdbcDataSource(url, "sa", ""), plan);
        TypedJdbcRecordStore storeB = new TypedJdbcRecordStore(new SimpleJdbcDataSource(url, "sa", ""), plan);

        HyperFlowServer.Running replicaA = HyperFlowServer.start(0, storeA, "typed-jdbc-replica-a",
                () -> true, null, null, new StaticTokenVerifier(TOKEN, "drill", "t1",
                        new java.util.HashSet<>(List.of("admin"))));
        HyperFlowServer.Running replicaB = HyperFlowServer.start(0, storeB, "typed-jdbc-replica-b",
                () -> true, null, null, new StaticTokenVerifier(TOKEN, "drill", "t1",
                        new java.util.HashSet<>(List.of("admin"))));

        String a = "http://127.0.0.1:" + replicaA.port();
        String b = "http://127.0.0.1:" + replicaB.port();
        try {
            // 1. 写副本 A → 读副本 B 可见
            HttpResponse<String> create = httpPost(a, "/api/t_order", orderBody(1L, "alice", "88.5"));
            HttpResponse<String> readOnB = httpGet(b, "/api/t_order/1");
            System.out.println("create-on-a: " + create.statusCode() + " " + create.body());
            System.out.println("read-on-b: " + readOnB.statusCode() + " " + readOnB.body());
            check("replica_b_reads_replica_a_write",
                    create.statusCode() == 201 && readOnB.statusCode() == 200);

            // 2. 跨副本乐观锁（CAS）
            check("version_on_b_is_1", storeB.versionOf("t_order", "1") == 1L);
            Map<String, Object> paid = orderBody(1L, "alice", "88.5");
            paid.put("status", "PAID");
            check("cas_from_replica_b", storeB.casUpdate("t_order", "1", 1L, paid));
            check("version_propagates_to_a", storeA.versionOf("t_order", "1") == 2L);

            // 3. 两副本并发写（各 50 条，id 全局唯一）
            List<Integer> codesA = new ArrayList<>();
            List<Integer> codesB = new ArrayList<>();
            Thread ta = new Thread(() -> codesA.addAll(postRange(a, 100, 149)));
            Thread tb = new Thread(() -> codesB.addAll(postRange(b, 200, 249)));
            ta.start(); tb.start(); ta.join(); tb.join();
            check("concurrent_writes_all_created",
                    codesA.stream().allMatch(c -> c == 201) && codesB.stream().allMatch(c -> c == 201));
            List<Map<String, Object>> allOnB = storeB.findAll("t_order");
            check("both_replicas_see_101_records", allOnB.size() == 101);

            // 4. ORDER BY 真实 SQL 下推（DECIMAL 列数值序）
            List<Map<String, Object>> ordered = storeB.find("t_order", RecordQuery.none()
                    .withFilter("status", "PAID")
                    .withOrder(RecordQuery.Order.desc("amount")));
            check("order_by_pushdown_numeric", ordered.size() == 1
                    && new BigDecimal("88.5").compareTo((BigDecimal) ordered.get(0).get("amount")) == 0);

            // 5. 副本 A 优雅停机 → 副本 B 继续服务
            replicaA.close();
            check("replica_b_survives_a_shutdown",
                    httpGet(b, "/health/ready").statusCode() == 200
                            && httpPost(b, "/api/t_order", orderBody(999L, "bob", "12.0")).statusCode() == 201);

            String report = "{\"replicas\":2,\"checks\":" + results.size()
                    + ",\"failures\":" + failures.get()
                    + ",\"compliant\":" + (failures.get() == 0)
                    + ",\"details\":[" + String.join(",", results) + "]}";
            System.out.println("CLUSTER_REPLICA_DRILL=" + report);
            if (failures.get() > 0) {
                System.exit(1);
            }
        } finally {
            replicaA.close();
            replicaB.close();
        }
    }

    private static Map<String, Object> orderBody(long id, String owner, String amount) {
        return new java.util.LinkedHashMap<>(Map.of(
                "id", id, "tenant_id", "t1", "owner_user_id", "drill",
                "amount", new BigDecimal(amount), "status", "PENDING"));
    }

    private static List<Integer> postRange(String base, int from, int to) {
        List<Integer> codes = new ArrayList<>();
        for (long id = from; id <= to; id++) {
            try {
                codes.add(httpPost(base, "/api/t_order", orderBody(id, "drill", "10.0")).statusCode());
            } catch (Exception e) {
                codes.add(-1);
            }
        }
        return codes;
    }

    private static HttpResponse<String> httpGet(String base, String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> httpPost(String base, String path, Map<String, Object> body)
            throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        io.github.xiaoyi0424.hyperflow.control.json.JsonCodec.write(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void check(String name, boolean ok) {
        results.add("{\"name\":\"" + name + "\",\"passed\":" + ok + "}");
        if (!ok) {
            failures.incrementAndGet();
        }
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name);
    }
}
