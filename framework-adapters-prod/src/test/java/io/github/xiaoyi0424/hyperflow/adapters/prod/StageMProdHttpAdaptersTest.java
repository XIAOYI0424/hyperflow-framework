package io.github.xiaoyi0424.hyperflow.adapters.prod;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.adapters.prod.gateway.ShenYuRouteRegistrar;
import io.github.xiaoyi0424.hyperflow.adapters.prod.mq.HttpEventPublisher;
import io.github.xiaoyi0424.hyperflow.adapters.prod.nacos.NacosPolicyPort;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 M 验收：Nacos 配置中心 / HTTP 事件发布 / ShenYu 网关注册（纯 JDK HTTP）。 */
class StageMProdHttpAdaptersTest {

    private HttpServer server;
    private int port;

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopFakeServer() {
        server.stop(0);
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void nacosPolicyPortRoundTripsThroughHttpOpenApi() throws IOException {
        // 有状态的 Nacos 配置端点：GET 返回当前内容，POST 解析 form 并更新 content
        AtomicReference<String> content = new AtomicReference<>("rateLimit.qps=5000\nkillSwitch=false");
        AtomicReference<String> postedForm = new AtomicReference<>();
        server.createContext("/nacos/v1/cs/configs", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                postedForm.set(form);
                for (String pair : form.split("&")) {
                    if (pair.startsWith("content=")) {
                        content.set(URLDecoder.decode(pair.substring("content=".length()),
                                StandardCharsets.UTF_8));
                    }
                }
                respondJson(exchange, 200, "ok");
            } else {
                respondJson(exchange, 200, content.get());
            }
        });
        NacosPolicyPort nacos = new NacosPolicyPort("http://127.0.0.1:" + port, "DEFAULT_GROUP", null);

        assertTrue(nacos.ping());
        assertEquals("5000", nacos.get("order.create", "rateLimit.qps").orElseThrow());
        assertFalse(nacos.get("order.create", "missing").isPresent());

        nacos.set("order.create", "rateLimit.qps", "1000");
        assertTrue(postedForm.get().contains("dataId=stability%2Forder.create.properties"),
                "dataId 按稳定约定编码: " + postedForm.get());
        assertEquals("1000", nacos.get("order.create", "rateLimit.qps").orElseThrow(),
                "热更新后下次读取即时生效");
        Map<String, String> snapshot = nacos.snapshot("order.create");
        assertEquals("1000", snapshot.get("rateLimit.qps"));
        assertEquals("false", snapshot.get("killSwitch"));
    }

    @Test
    void httpEventPublisherPublishesJsonAndIntegratesOutboxRelay() throws IOException {
        List<String> bodies = new ArrayList<>();
        server.createContext("/events", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respondJson(exchange, 200, "ok");
        });
        HttpEventPublisher publisher = new HttpEventPublisher(
                "http://127.0.0.1:" + port + "/events", Duration.ofSeconds(2));
        assertTrue(publisher.ping());

        OutboxPort outbox = new InTestOutbox();
        outbox.append(new OutboxMessage("evt-1", "order", "OrderCreated", Map.of("id", 7)));
        io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay relay =
                new io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay(outbox, publisher);
        assertEquals(1, relay.drainOnce());
        assertEquals(1, bodies.stream().filter(b -> b.contains("evt-1")).count(),
                "OutboxRelay 仅投递一次（ping GET 不算事件）");
        assertTrue(bodies.stream().anyMatch(b -> b.contains("\"eventType\":\"OrderCreated\"")));
        assertTrue(bodies.stream().anyMatch(b -> b.contains("\"payload\":{\"id\":7}")));
        assertEquals(0, outbox.pending().size(), "投递成功后 Outbox 清零");
    }

    @Test
    void eventPublisherFailureRetainsMessageForRelayRetry() throws IOException {
        server.createContext("/down", exchange -> exchange.sendResponseHeaders(500, -1));
        HttpEventPublisher publisher = new HttpEventPublisher(
                "http://127.0.0.1:" + port + "/down", Duration.ofSeconds(2));
        OutboxPort outbox = new InTestOutbox();
        outbox.append(new OutboxMessage("evt-9", "order", "OrderCreated", Map.of("id", 9)));
        io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay relay =
                new io.github.xiaoyi0424.hyperflow.stability.outbox.OutboxRelay(outbox, publisher);
        assertEquals(0, relay.drainOnce(), "投递失败保留待投");
        assertEquals(1, outbox.pending().size());
    }

    @Test
    void shenYuRegistrarPostsRouteMetadata() throws IOException {
        List<String> bodies = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        server.createContext("/soul-admin/route/register", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            paths.add(exchange.getRequestURI().getPath());
            respondJson(exchange, 200, "{\"registered\":true}");
        });
        ShenYuRouteRegistrar registrar = new ShenYuRouteRegistrar(
                "http://127.0.0.1:" + port, "admin-token");
        assertTrue(registrar.ping());

        Map<String, Object> result = registrar.registerRoute("/api/t_order", "order-upstream:8080", 10);
        assertEquals(Boolean.TRUE, result.get("registered"));
        assertTrue(bodies.get(0).contains("\"uri\":\"/api/t_order\""));
        assertTrue(bodies.get(0).contains("\"upstream\":\"order-upstream:8080\""));
        assertTrue(bodies.get(0).contains("\"grayWeight\":10"));
        assertEquals("/soul-admin/route/register", paths.get(0));
    }

    @Test
    void nacosFailClosedWhenNacosDown() {
        // 停掉 Nacos（fake server）→ 连接拒绝 → 探针 fail-closed、读取抛异常
        server.stop(0);
        NacosPolicyPort nacos = new NacosPolicyPort("http://127.0.0.1:" + port, "DEFAULT_GROUP", null);
        assertFalse(nacos.ping(), "Nacos 不可达时探针 fail-closed");
        assertThrows(IllegalStateException.class, () -> nacos.get("order.create", "rateLimit.qps"));
    }

    static final class InTestOutbox implements OutboxPort {
        private final Map<String, OutboxMessage> messages = new LinkedHashMap<>();

        @Override
        public void append(OutboxMessage message) {
            messages.put(message.id(), message);
        }

        @Override
        public List<OutboxMessage> pending() {
            return new ArrayList<>(messages.values());
        }

        @Override
        public void markSent(String id) {
            messages.remove(id);
        }
    }
}
