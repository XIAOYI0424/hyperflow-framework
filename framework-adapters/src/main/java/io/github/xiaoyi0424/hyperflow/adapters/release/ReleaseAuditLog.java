package io.github.xiaoyi0424.hyperflow.adapters.release;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 13 · 发布审计日志：不可变追加记录发布决策（晋级/阻断/回滚/冲突），
 * 支持按发布单号与环境检索，供合规归档与事后追溯。
 */
public final class ReleaseAuditLog {
    public record Entry(String releaseId, String environment, String action, String detail,
                        Instant timestamp) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("releaseId", releaseId);
            m.put("environment", environment);
            m.put("action", action);
            m.put("detail", detail);
            m.put("timestamp", timestamp.toString());
            return m;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void append(String releaseId, String environment, String action, String detail) {
        entries.add(new Entry(releaseId, environment, action, detail, Instant.now()));
    }

    public List<Entry> forRelease(String releaseId) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.releaseId().equals(releaseId)) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    public List<Entry> forEnvironment(String environment) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.environment().equals(environment)) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    public List<Map<String, Object>> export() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entry e : entries) {
            out.add(e.toMap());
        }
        return List.copyOf(out);
    }

    public int size() {
        return entries.size();
    }
}
