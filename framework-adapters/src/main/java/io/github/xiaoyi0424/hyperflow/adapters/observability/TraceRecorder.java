package io.github.xiaoyi0424.hyperflow.adapters.observability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 10 · 链路追踪内核（纯 JDK）：traceId 贯通、span 父子关系、耗时与错误状态记录，
 * 导出结构化追踪数据供 SkyWalking/OTLP 适配器接入，业务代码不感知。
 */
public final class TraceRecorder {
    private final Map<String, Span> spans = new LinkedHashMap<>();

    public record Span(String spanId, String parentSpanId, String traceId, String name,
                       long startNanos, long durationNanos, boolean error) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("spanId", spanId);
            m.put("parentSpanId", parentSpanId);
            m.put("traceId", traceId);
            m.put("name", name);
            m.put("durationMs", durationNanos / 1_000_000L);
            m.put("error", error);
            return m;
        }
    }

    /** 记录一个 span；parentSpanId 为 null 表示根 span。 */
    public Span record(String spanId, String parentSpanId, String traceId, String name,
                       long durationNanos, boolean error) {
        long start = System.nanoTime() - durationNanos;
        Span span = new Span(spanId, parentSpanId, traceId, name, start, durationNanos, error);
        spans.put(spanId, span);
        return span;
    }

    /** 导出某条链路的全部 span（按 traceId 聚合）。 */
    public List<Span> trace(String traceId) {
        List<Span> out = new ArrayList<>();
        for (Span s : spans.values()) {
            if (s.traceId().equals(traceId)) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    public List<Map<String, Object>> export() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Span s : spans.values()) {
            out.add(s.toMap());
        }
        return List.copyOf(out);
    }

    public int spanCount() {
        return spans.size();
    }
}
