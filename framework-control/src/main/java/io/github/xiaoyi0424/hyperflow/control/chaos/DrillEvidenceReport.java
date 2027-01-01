package io.github.xiaoyi0424.hyperflow.control.chaos;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 补齐阶段 T · 运维演练证据归档：汇总 7 项故障注入演练、灰度回滚与 PITR 恢复
 * 的结构化证据，导出可归档 JSON（供集群演练对照与审计）。
 */
public final class DrillEvidenceReport {
    public record Entry(String category, String name, boolean passed, long durationMs, String note) {
    }

    private final List<Entry> entries = new ArrayList<>();

    public void record(String category, String name, boolean passed, long durationMs, String note) {
        entries.add(new Entry(category, name, passed, durationMs, note));
    }

    public void recordFault(String fault, boolean expectedBehavior, long durationMs, String note) {
        record("fault-injection", fault, expectedBehavior, durationMs, note);
    }

    public void recordGrayRollback(boolean passed, long durationMs, String note) {
        record("gray-rollback", "gateway one-click rollback", passed, durationMs, note);
    }

    public void recordPitr(boolean passed, long rpoSeconds, long rtoMs, int restoredRecords) {
        record("pitr-restore", "full+w restore to T-1s", passed, rtoMs,
                "RPO=" + rpoSeconds + "s, RTO=" + rtoMs + "ms, restored=" + restoredRecords);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", Instant.now().toString());
        out.put("total", entries.size());
        out.put("passed", entries.stream().filter(Entry::passed).count());
        out.put("failed", entries.stream().filter(e -> !e.passed()).count());
        out.put("compliant", entries.stream().allMatch(Entry::passed));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Entry e : entries) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("category", e.category());
            item.put("name", e.name());
            item.put("passed", e.passed());
            item.put("durationMs", e.durationMs());
            item.put("note", e.note());
            items.add(item);
        }
        out.put("entries", items);
        return out;
    }

    public String toJson() {
        return JsonCodec.write(toMap());
    }
}
