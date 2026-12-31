package io.github.xiaoyi0424.hyperflow.adapters.prod.redis;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 补齐阶段 K · 纯 JDK Redis RESP 协议客户端（RESP2）：
 * 以内联数组（`*N` + 逐参数 `$len` 批量字符串）发送命令，解析 RESP 回复
 * （简单字符串/错误/整数/批量字符串/空/数组），零第三方依赖。
 *
 * <p>线程安全：同一连接上的命令串行执行；连接失败/协议错误抛 {@link IOException}，
 * 由上层（ResilientCache 等）按降级策略处理。
 */
public final class RespClient implements AutoCloseable {
    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    /** Redis 错误回复（`-` 前缀）。 */
    public static final class RedisProtocolError extends RuntimeException {
        public RedisProtocolError(String message) {
            super(message);
        }
    }

    public RespClient(String host, int port, int timeoutMs) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    /** 发送命令并返回回复：简单/批量字符串返回 String，整数返回 Long，空回复返回 null。 */
    public synchronized Object sendCommand(String... args) throws IOException {
        StringBuilder header = new StringBuilder("*").append(args.length).append("\r\n");
        for (String arg : args) {
            byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
            header.append('$').append(bytes.length).append("\r\n");
            write(header.toString().getBytes(StandardCharsets.UTF_8));
            write(bytes);
            write("\r\n".getBytes(StandardCharsets.UTF_8));
            header = new StringBuilder();
        }
        out.flush();
        return readReply();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    private void write(byte[] bytes) throws IOException {
        out.write(bytes);
    }

    private Object readReply() throws IOException {
        int type = in.read();
        if (type == -1) {
            throw new IOException("Connection closed by redis");
        }
        String line = readLine();
        return switch (type) {
            case '+' -> line;
            case '-' -> throw new RedisProtocolError(line);
            case ':' -> Long.parseLong(line);
            case '$' -> readBulk(Integer.parseInt(line));
            case '*' -> readArray(Integer.parseInt(line));
            default -> throw new IOException("Unknown RESP type: " + (char) type);
        };
    }

    private Object readBulk(int length) throws IOException {
        if (length == -1) {
            return null;
        }
        byte[] bytes = in.readNBytes(length);
        readCrlf();
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private List<Object> readArray(int length) throws IOException {
        List<Object> out = new ArrayList<>(Math.max(0, length));
        for (int i = 0; i < length; i++) {
            out.add(readReply());
        }
        return out;
    }

    private String readLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') {
                sb.append((char) c);
            }
        }
        if (c == -1) {
            throw new IOException("Connection closed while reading reply");
        }
        return sb.toString();
    }

    private void readCrlf() throws IOException {
        int cr = in.read();
        int lf = in.read();
        if (cr != '\r' || lf != '\n') {
            throw new IOException("Malformed RESP terminator");
        }
    }
}
