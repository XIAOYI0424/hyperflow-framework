package io.github.xiaoyi0424.hyperflow.adapters.observability;

import java.util.List;
import java.util.Map;

/**
 * 阶段 10 · Prometheus 文本格式导出器：把 MetricsRegistry 快照渲染为
 * {@code # HELP/# TYPE + 指标} 文本，零第三方依赖，可直接被 Prometheus 抓取。
 */
public final class PrometheusTextExporter {

    public String render(Map<String, Object> snapshot, String jobName) {
        StringBuilder sb = new StringBuilder();
        writeGauge(sb, jobName + "_traffic", "Total requests in window",
                ((Number) snapshot.getOrDefault("traffic", 0)).doubleValue());
        writeGauge(sb, jobName + "_errors", "Total errors in window",
                ((Number) snapshot.getOrDefault("errors", 0)).doubleValue());
        writeGauge(sb, jobName + "_error_rate", "Error rate in window",
                ((Number) snapshot.getOrDefault("errorRate", 0.0)).doubleValue());
        writeGauge(sb, jobName + "_p99_ms", "P99 latency in ms",
                ((Number) snapshot.getOrDefault("p99Ms", 0)).doubleValue());
        writeGauge(sb, jobName + "_saturation", "Saturation ratio",
                ((Number) snapshot.getOrDefault("saturation", 0.0)).doubleValue());
        writeLabels(sb, jobName + "_alerts", "Active alert count",
                (List<?>) snapshot.getOrDefault("alerts", List.of()));
        return sb.toString();
    }

    private static void writeGauge(StringBuilder sb, String name, String help, double value) {
        sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
        sb.append("# TYPE ").append(name).append(" gauge\n");
        sb.append(name).append(' ').append(value).append('\n');
    }

    private static void writeLabels(StringBuilder sb, String name, String help, List<?> values) {
        sb.append("# HELP ").append(name).append(' ').append(help).append('\n');
        sb.append("# TYPE ").append(name).append(" gauge\n");
        sb.append(name).append(' ').append(values.size()).append('\n');
        for (Object v : values) {
            sb.append(name).append("{alert=\"").append(v).append("\"} 1\n");
        }
    }
}
