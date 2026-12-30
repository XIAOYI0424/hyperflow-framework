package io.github.xiaoyi0424.hyperflow.adapters.observability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 黄金四指标（延迟/流量/错误/饱和度）+ 告警规则 + 容量估算模型（纯 JDK）。
 * 生产可对接 Prometheus/Grafana，指标契约不变。
 */
public final class MetricsRegistry {
    private final List<Sample> samples = new ArrayList<>();
    private double errorRateThreshold = 0.01;
    private long p99ThresholdMs = 200;

    public synchronized void record(long latencyMs, boolean error) {
        samples.add(new Sample(latencyMs, error));
    }

    public synchronized Map<String, Object> snapshot() {
        int total = samples.size();
        long errors = samples.stream().filter(s -> s.error).count();
        List<Long> latencies = samples.stream().map(s -> s.latencyMs).sorted().toList();
        long p99 = latencies.isEmpty() ? 0 : latencies.get((int) Math.ceil(latencies.size() * 0.99) - 1);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("traffic", total);
        out.put("errors", errors);
        out.put("errorRate", total == 0 ? 0.0 : (double) errors / total);
        out.put("p99Ms", p99);
        out.put("saturation", Math.min(1.0, inFlightApprox()));
        out.put("alerts", alerts(total == 0 ? 0.0 : (double) errors / total, p99));
        return out;
    }

    private List<String> alerts(double errorRate, long p99) {
        List<String> out = new ArrayList<>();
        if (errorRate > errorRateThreshold) {
            out.add("ERROR_RATE_HIGH");
        }
        if (p99 > p99ThresholdMs) {
            out.add("P99_LATENCY_HIGH");
        }
        return out;
    }

    private double inFlightApprox() {
        return samples.size() > 1000 ? 1.0 : samples.size() / 1000.0;
    }

    /** 按 DB 单库能力倒推前端可承载 QPS：qps = dbQps * (1 - writeRatio * writeAmplification)。 */
    public static long estimateCapacity(long dbQps, double writeRatio, double writeAmplification) {
        if (dbQps <= 0 || writeRatio < 0 || writeRatio > 1 || writeAmplification < 1) {
            throw new IllegalArgumentException("invalid capacity params");
        }
        return (long) (dbQps / (1 - writeRatio + writeRatio * writeAmplification));
    }

    private record Sample(long latencyMs, boolean error) {
    }
}
