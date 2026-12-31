package io.github.xiaoyi0424.hyperflow.adapters.prod.redis;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 测试用最小 RESP 服务器：实现 PING/SET/SETEX/GET/DEL 命令的真实 RESP2 协议，
 * 用于在不依赖真实 Redis 进程的情况下验证客户端与适配器。
 */
public final class FakeRespServer implements AutoCloseable {
    private final ServerSocket serverSocket;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake-resp");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Map<String, String> data = new ConcurrentHashMap<>();
    private final List<Socket> openSockets = new ArrayList<>();

    private FakeRespServer(ServerSocket serverSocket) {
        this.serverSocket = serverSocket;
        Thread acceptor = new Thread(this::acceptLoop, "fake-resp-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    public static FakeRespServer start() throws IOException {
        return new FakeRespServer(new ServerSocket(0));
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    @Override
    public void close() {
        running.set(false);
        pool.shutdownNow();
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // 关闭时忽略端口释放异常
        }
        synchronized (openSockets) {
            for (Socket socket : openSockets) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // 强制断开全部已接受连接，模拟 Redis 宕机
                }
            }
            openSockets.clear();
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                synchronized (openSockets) {
                    openSockets.add(socket);
                }
                pool.submit(() -> handle(socket));
            } catch (IOException e) {
                if (running.get()) {
                    // 可能在 close 时触发，忽略
                }
            }
        }
    }

    private void handle(Socket socket) {
        try (socket;
             BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
             OutputStream out = socket.getOutputStream()) {
            while (true) {
                int type = in.read();
                if (type == -1) {
                    return;
                }
                if (type != '*') {
                    throw new IOException("Expected '*' request header");
                }
                int argCount = Integer.parseInt(readLine(in));
                List<String> args = new ArrayList<>(argCount);
                for (int i = 0; i < argCount; i++) {
                    int dollar = in.read();
                    if (dollar != '$') {
                        throw new IOException("Expected '$' bulk header");
                    }
                    int length = Integer.parseInt(readLine(in));
                    byte[] bytes = in.readNBytes(length);
                    args.add(new String(bytes, StandardCharsets.UTF_8));
                    int cr = in.read();
                    int lf = in.read();
                    if (cr != '\r' || lf != '\n') {
                        throw new IOException("Malformed bulk terminator");
                    }
                }
                out.write(command(args).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException ignored) {
            // 客户端断开或关闭，结束该连接处理
        } finally {
            synchronized (openSockets) {
                openSockets.remove(socket);
            }
        }
    }

    private String command(List<String> args) {
        String command = args.get(0).toUpperCase();
        try {
            return switch (command) {
                case "PING" -> "+PONG\r\n";
                case "SET" -> {
                    data.put(args.get(1), args.get(2));
                    yield "+OK\r\n";
                }
                case "SETEX" -> {
                    data.put(args.get(1), args.get(3));
                    yield "+OK\r\n";
                }
                case "GET" -> {
                    String value = data.get(args.get(1));
                    yield value == null ? "$-1\r\n"
                            : "$" + value.getBytes(StandardCharsets.UTF_8).length + "\r\n" + value + "\r\n";
                }
                case "DEL" -> data.remove(args.get(1)) == null ? ":0\r\n" : ":1\r\n";
                default -> "-ERR unknown command '" + command + "'\r\n";
            };
        } catch (RuntimeException e) {
            return "-ERR " + e.getMessage() + "\r\n";
        }
    }

    private String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') {
                sb.append((char) c);
            }
        }
        return sb.toString();
    }
}
