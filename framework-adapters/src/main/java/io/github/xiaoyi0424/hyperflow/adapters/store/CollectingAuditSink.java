package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.observability.AuditSink;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 审计收集器（MVP/测试用）；可替换为 ELK/审计库适配器。 */
public final class CollectingAuditSink implements AuditSink {
    private final List<Map<String, Object>> events = new ArrayList<>();

    @Override
    public synchronized void record(Map<String, Object> event) {
        events.add(java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(event)));
    }

    public synchronized List<Map<String, Object>> events() {
        return List.copyOf(events);
    }
}
