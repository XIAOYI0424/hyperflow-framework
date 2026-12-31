package io.github.xiaoyi0424.hyperflow.adapters.finops;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 15 · 用量计量：按租户/模块归集请求数、存储量、计算量，支持累计与快照查询，
 * 为配额判定、成本分摊与预算预警提供数据源。
 */
public final class UsageMeter {
    public record Usage(String tenantId, String module, long requests, long storageMb, long computeMs) {
    }

    private final Map<String, long[]> totals = new LinkedHashMap<>();

    public void recordRequest(String tenantId, String module, long count) {
        cell(tenantId, module)[0] += count;
    }

    public void recordStorage(String tenantId, String module, long mb) {
        cell(tenantId, module)[1] += mb;
    }

    public void recordCompute(String tenantId, String module, long ms) {
        cell(tenantId, module)[2] += ms;
    }

    public Usage usage(String tenantId, String module) {
        long[] v = totals.getOrDefault(tenantId + ":" + module, new long[3]);
        return new Usage(tenantId, module, v[0], v[1], v[2]);
    }

    /** 某租户下所有模块的汇总用量。 */
    public Usage tenantUsage(String tenantId) {
        long[] sum = new long[3];
        for (Map.Entry<String, long[]> e : totals.entrySet()) {
            if (e.getKey().startsWith(tenantId + ":")) {
                for (int i = 0; i < 3; i++) {
                    sum[i] += e.getValue()[i];
                }
            }
        }
        return new Usage(tenantId, "ALL", sum[0], sum[1], sum[2]);
    }

    public Map<String, long[]> snapshot() {
        Map<String, long[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, long[]> e : totals.entrySet()) {
            out.put(e.getKey(), e.getValue().clone());
        }
        return out;
    }

    private long[] cell(String tenantId, String module) {
        return totals.computeIfAbsent(tenantId + ":" + module, k -> new long[3]);
    }
}
