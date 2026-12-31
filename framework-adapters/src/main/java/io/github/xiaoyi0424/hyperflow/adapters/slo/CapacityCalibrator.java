package io.github.xiaoyi0424.hyperflow.adapters.slo;

import io.github.xiaoyi0424.hyperflow.adapters.observability.MetricsRegistry;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 8 · 容量与成本校准：按实测 DB QPS 与读写比倒推前端可承载流量，
 * 并给出限流/舱壁/超时策略的调优建议（供 PolicyAdvisor 人工审批后生效）。
 */
public final class CapacityCalibrator {

    public Map<String, Object> calibrate(long measuredDbQps, double writeRatio,
                                         double writeAmplification, double safetyFactor) {
        if (measuredDbQps <= 0 || safetyFactor <= 0 || safetyFactor > 1) {
            throw new IllegalArgumentException("invalid calibration params");
        }
        long rawQps = MetricsRegistry.estimateCapacity(measuredDbQps, writeRatio, writeAmplification);
        long safeQps = Math.max(1, (long) (rawQps * safetyFactor));
        Map<String, Object> advice = new LinkedHashMap<>();
        advice.put("estimatedFrontendQps", rawQps);
        advice.put("safeFrontendQps", safeQps);
        advice.put("rateLimitQps", safeQps);
        advice.put("bulkheadPerTenant", Math.max(1, (int) Math.sqrt(safeQps)));
        advice.put("timeoutBudgetMs", 200);
        return advice;
    }
}
