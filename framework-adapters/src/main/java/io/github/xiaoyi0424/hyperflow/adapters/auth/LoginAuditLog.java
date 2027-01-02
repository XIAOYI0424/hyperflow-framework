package io.github.xiaoyi0424.hyperflow.adapters.auth;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 登录审计日志（补齐阶段 AT）：有界环形记录登录事件（成功/失败），
 * 供 admin 查询（{@code GET /auth/audit}）。**永不记录口令内容**；
 * 超过容量丢弃最旧事件。
 */
public final class LoginAuditLog {
    /** 登录事件：仅包含用户名、结果、来源地址与原因码（不含口令）。 */
    public record Event(long timeMs, String username, boolean success, String remoteAddr, String reason) {
    }

    private final Deque<Event> events = new ArrayDeque<>();
    private final int capacity;

    public LoginAuditLog() {
        this(200);
    }

    public LoginAuditLog(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.capacity = capacity;
    }

    /** 记录一次登录事件（线程安全；detail 不得携带口令）。 */
    public synchronized void record(String username, boolean success, String remoteAddr, String reason) {
        if (events.size() >= capacity) {
            events.pollFirst();
        }
        events.addLast(new Event(System.currentTimeMillis(),
                username == null ? "" : username, success,
                remoteAddr == null ? "" : remoteAddr,
                reason == null ? "" : reason));
    }

    /** 最近事件（新→旧），不含任何口令内容。 */
    public synchronized List<Map<String, Object>> recent() {
        List<Map<String, Object>> out = new ArrayList<>();
        var iterator = events.descendingIterator();
        while (iterator.hasNext()) {
            Event event = iterator.next();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("timeMs", event.timeMs());
            row.put("username", event.username());
            row.put("success", event.success());
            row.put("remoteAddr", event.remoteAddr());
            row.put("reason", event.reason());
            out.add(row);
        }
        return out;
    }

    public synchronized int size() {
        return events.size();
    }
}
