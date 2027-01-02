package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 存储监控装饰器（补齐阶段 AR）：包装任意 {@link RecordStorePort}，
 * 按「模型 × 操作」统计调用数、失败数与累计耗时，并支持 Prometheus 文本渲染——
 * 存储层指标随 {@code /metrics} 端点一并暴露（黄金四指标之外的存储维度）。
 *
 * <p>装饰器只做观测，不改变任何存储语义：透传全部方法（含查询下推与 CAS）。
 */
public final class InstrumentedRecordStore implements RecordStorePort {
    private final RecordStorePort delegate;
    private final ConcurrentHashMap<String, Stats> stats = new ConcurrentHashMap<>();

    private static final class Stats {
        final LongAdder count = new LongAdder();
        final LongAdder failures = new LongAdder();
        final LongAdder totalNanos = new LongAdder();
    }

    public InstrumentedRecordStore(RecordStorePort delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    public RecordStorePort delegate() {
        return delegate;
    }

    private static String key(String model, String op) {
        return model + "|" + op;
    }

    private void record(String model, String op, long startNanos, boolean failed) {
        Stats s = stats.computeIfAbsent(key(model, op), k -> new Stats());
        s.count.increment();
        s.totalNanos.add(System.nanoTime() - startNanos);
        if (failed) {
            s.failures.increment();
        }
    }

    private void invoke(String model, String op, Runnable call) {
        long start = System.nanoTime();
        boolean failed = false;
        try {
            call.run();
        } catch (RuntimeException e) {
            failed = true;
            throw e;
        } finally {
            record(model, op, start, failed);
        }
    }

    private <T> T invoke(String model, String op, java.util.function.Supplier<T> call) {
        long start = System.nanoTime();
        boolean failed = false;
        try {
            return call.get();
        } catch (RuntimeException e) {
            failed = true;
            throw e;
        } finally {
            record(model, op, start, failed);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        invoke(model, "insert", () -> delegate.insert(model, id, record));
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        return invoke(model, "findById", () -> delegate.findById(model, id));
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        return invoke(model, "findAll", () -> delegate.findAll(model));
    }

    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        return invoke(model, "find", () -> delegate.find(model, query));
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        invoke(model, "update", () -> delegate.update(model, id, record));
    }

    @Override
    public void delete(String model, String id) {
        invoke(model, "delete", () -> delegate.delete(model, id));
    }

    @Override
    public long versionOf(String model, String id) {
        return invoke(model, "versionOf", () -> delegate.versionOf(model, id));
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        return invoke(model, "casUpdate", () -> delegate.casUpdate(model, id, expectedVersion, record));
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        invoke("batch", "batch", () -> delegate.batch(operations));
    }

    /** 监控快照：每行 = {model, op, count, failures, totalMs, avgMs}。 */
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Stats> e : new java.util.TreeMap<>(stats).entrySet()) {
            int sep = e.getKey().indexOf('|');
            String model = e.getKey().substring(0, sep);
            String op = e.getKey().substring(sep + 1);
            Stats s = e.getValue();
            long count = s.count.sum();
            double totalMs = s.totalNanos.sum() / 1_000_000.0;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("model", model);
            row.put("op", op);
            row.put("count", count);
            row.put("failures", s.failures.sum());
            row.put("totalMs", Math.round(totalMs * 100.0) / 100.0);
            row.put("avgMs", count == 0 ? 0.0 : Math.round(totalMs / count * 100.0) / 100.0);
            out.add(row);
        }
        return List.copyOf(out);
    }

    /** Prometheus 文本渲染：{@code <job>_store_total{model=...,op=...}} 等指标行。 */
    public String renderPrometheus(String jobName) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : snapshot()) {
            String labels = "{model=\"" + row.get("model") + "\",op=\"" + row.get("op") + "\"}";
            gauge(sb, jobName + "_store_total", "Storage operation calls", labels,
                    ((Number) row.get("count")).doubleValue());
            gauge(sb, jobName + "_store_failures", "Storage operation failures", labels,
                    ((Number) row.get("failures")).doubleValue());
            gauge(sb, jobName + "_store_avg_ms", "Storage operation avg latency in ms", labels,
                    ((Number) row.get("avgMs")).doubleValue());
        }
        return sb.toString();
    }

    private static void gauge(StringBuilder sb, String name, String help,
                              String labels, double value) {
        sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
        sb.append("# TYPE ").append(name).append(" gauge\n");
        sb.append(name).append(labels).append(' ').append(value).append('\n');
    }
}
