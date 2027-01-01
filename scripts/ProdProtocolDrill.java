import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.adapters.prod.gateway.ShenYuRouteRegistrar;
import io.github.xiaoyi0424.hyperflow.adapters.prod.mq.HttpEventPublisher;
import io.github.xiaoyi0424.hyperflow.adapters.prod.nacos.NacosPolicyPort;
import io.github.xiaoyi0424.hyperflow.adapters.prod.redis.RedisCachePort;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 真实协议适配器联调演练（单文件 JDK 21，零第三方依赖）。
 *
 * <p>用纯 JDK 起真实 TCP RESP2 与 HTTP 协议服务端（模拟 Redis / Nacos / ShenYu Admin / 事件网关），
 * 再用框架真实 prod 适配器客户端逐一验证 ping / 读写 / 注册 / 发布，输出结构化 JSON 证据。
 * 用于无实体中间件环境下验证协议实现正确性；实体集群联调仍需真实基础设施。
 */
public final class ProdProtocolDrill {

    private static final List<String> results = new ArrayList<>();
    private static final AtomicInteger failures = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        // 1. 真实 RESP2 TCP 服务端
        RespServer redis = RespServer.start();
        // 2. 真实 HTTP 服务端（Nacos / ShenYu / Event）
        HttpServer http = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicInteger eventCount = new AtomicInteger();
        AtomicInteger routeCount = new AtomicInteger();
        http.createContext("/nacos/v1/cs/configs", ex -> {
            String body = "timeoutMs=1500\nrate=100\n";
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        http.createContext("/shenyu/admin", ex -> {
            byte[] b = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        http.createContext("/shenyu/admin/soul-admin/route/register", ex -> {
            ex.getRequestBody().readAllBytes();
            routeCount.incrementAndGet();
            byte[] b = "{\"code\":200}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        http.createContext("/events", ex -> {
            ex.getRequestBody().readAllBytes();
            if ("POST".equals(ex.getRequestMethod())) {
                eventCount.incrementAndGet();
            }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        http.start();
        String httpBase = "http://127.0.0.1:" + http.getAddress().getPort();

        try {
            // Redis RESP2 真实协议：PING / SETEX / GET / DEL
            RedisCachePort cache = new RedisCachePort("127.0.0.1", redis.port(), 2000);
            check("redis.ping", cache.ping());
            cache.put("hf:drill", "value-42", 60);
            check("redis.get", "value-42".equals(cache.get("hf:drill").orElse("").toString()));
            cache.evict("hf:drill");
            check("redis.evict", cache.get("hf:drill").isEmpty());

            // Nacos HTTP OpenAPI 真实协议
            NacosPolicyPort policy = new NacosPolicyPort(httpBase, "DEFAULT_GROUP", "");
            check("nacos.ping", policy.ping());
            check("nacos.snapshot", policy.snapshot("timeout").containsKey("timeoutMs"));

            // ShenYu Admin HTTP 真实协议
            ShenYuRouteRegistrar registrar = new ShenYuRouteRegistrar(httpBase + "/shenyu/admin", "token");
            check("shenyu.ping", registrar.ping());
            Map<String, Object> route = registrar.registerRoute("/api/order", "10.0.0.1:8080", 30);
            check("shenyu.registerRoute", Boolean.TRUE.equals(route.get("registered")) && routeCount.get() == 1);

            // HTTP 事件收口真实协议
            HttpEventPublisher publisher = new HttpEventPublisher(httpBase + "/events", Duration.ofSeconds(3));
            check("event.ping", publisher.ping());
            publisher.accept(new OutboxMessage("evt-drill-1", "order", "OrderCreated", Map.of("id", 1)));
            check("event.publish", eventCount.get() == 1);
            publisher.close();

            String report = "{\"port\":\"" + httpBase + "\",\"redisPort\":" + redis.port()
                    + ",\"checks\":" + results.size() + ",\"failures\":" + failures.get()
                    + ",\"compliant\":" + (failures.get() == 0) + ",\"details\":" + String.join(",", results) + "}";
            System.out.println("PROD_PROTOCOL_DRILL=" + report);
            if (failures.get() > 0) {
                System.exit(1);
            }
        } finally {
            redis.close();
            http.stop(0);
        }
    }

    private static void check(String name, boolean ok) {
        results.add("{\"name\":\"" + name + "\",\"passed\":" + ok + "}");
        if (!ok) {
            failures.incrementAndGet();
        }
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name);
    }

    /** 最小真实 RESP2 TCP 服务端：支持 PING / SET / SETEX / GET / DEL。 */
    private static final class RespServer implements AutoCloseable {
        private final ServerSocket server;
        private final Map<String, String> data = new ConcurrentHashMap<>();
        private final List<Socket> sockets = new ArrayList<>();
        private volatile boolean running = true;

        private RespServer(ServerSocket server) {
            this.server = server;
            Thread t = new Thread(this::acceptLoop, "drill-resp-accept");
            t.setDaemon(true);
            t.start();
        }

        static RespServer start() throws IOException {
            return new RespServer(new ServerSocket(0));
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket s = server.accept();
                    synchronized (sockets) { sockets.add(s); }
                    Thread worker = new Thread(() -> handle(s), "drill-resp-worker");
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException e) {
                    if (running) { break; }
                }
            }
        }

        private void handle(Socket s) {
            try (BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                 BufferedOutputStream out = new BufferedOutputStream(s.getOutputStream())) {
                while (running) {
                    String[] args = readCommand(in);
                    if (args == null) { break; }
                    String cmd = args[0].toUpperCase();
                    switch (cmd) {
                        case "PING" -> out.write("+PONG\r\n".getBytes(StandardCharsets.UTF_8));
                        case "SET" -> {
                            data.put(args[1], args[2]);
                            out.write("+OK\r\n".getBytes(StandardCharsets.UTF_8));
                        }
                        case "SETEX" -> {
                            data.put(args[1], args[3]);
                            out.write("+OK\r\n".getBytes(StandardCharsets.UTF_8));
                        }
                        case "GET" -> {
                            String v = data.get(args[1]);
                            if (v == null) { out.write("$-1\r\n".getBytes(StandardCharsets.UTF_8)); }
                            else {
                                byte[] b = v.getBytes(StandardCharsets.UTF_8);
                                out.write(("$" + b.length + "\r\n").getBytes(StandardCharsets.UTF_8));
                                out.write(b);
                                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        case "DEL" -> {
                            data.remove(args[1]);
                            out.write(":1\r\n".getBytes(StandardCharsets.UTF_8));
                        }
                        default -> out.write("-ERR unknown\r\n".getBytes(StandardCharsets.UTF_8));
                    }
                    out.flush();
                }
            } catch (IOException ignored) {
                // 连接关闭
            }
        }

        private static String[] readCommand(BufferedInputStream in) throws IOException {
            int first = in.read();
            if (first == -1) { return null; }
            if (first != '*') { return null; }
            int count = Integer.parseInt(readLine(in));
            String[] args = new String[count];
            for (int i = 0; i < count; i++) {
                if (in.read() != '$') { return null; }
                int len = Integer.parseInt(readLine(in));
                byte[] buf = new byte[len];
                int off = 0;
                while (off < len) {
                    int n = in.read(buf, off, len - off);
                    if (n < 0) { return null; }
                    off += n;
                }
                in.read(); in.read(); // CRLF
                args[i] = new String(buf, StandardCharsets.UTF_8);
            }
            return args;
        }

        private static String readLine(BufferedInputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\r') { continue; }
                if (c == '\n') { break; }
                sb.append((char) c);
            }
            return sb.toString();
        }

        @Override
        public void close() {
            running = false;
            try { server.close(); } catch (IOException ignored) { /* ignore */ }
            synchronized (sockets) {
                for (Socket s : sockets) {
                    try { s.close(); } catch (IOException ignored) { /* ignore */ }
                }
            }
        }
    }
}
