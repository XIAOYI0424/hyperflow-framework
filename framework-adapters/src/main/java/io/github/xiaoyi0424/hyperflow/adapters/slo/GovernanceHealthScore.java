package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 10 · 治理健康评分：把错误预算、燃烧率告警、配置漂移、演练通过、
 * 插件签名、追踪覆盖等治理信号聚合为 0~100 健康评分与分级。
 */
public final class GovernanceHealthScore {
    public enum Level {
        HEALTHY, AT_RISK, CRITICAL
    }

    /** 各维度权重合计 100。 */
    public Map<String, Integer> score(Map<String, Object> signals) {
        boolean budgetOk = Boolean.TRUE.equals(signals.get("budgetOk"));
        boolean p99Ok = Boolean.TRUE.equals(signals.get("p99Ok"));
        boolean drillsOk = Boolean.TRUE.equals(signals.get("drillsOk"));
        boolean signaturesOk = Boolean.TRUE.equals(signals.get("signaturesOk"));
        boolean noDrift = Boolean.TRUE.equals(signals.get("noDrift"));
        boolean traceCovered = Boolean.TRUE.equals(signals.get("traceCovered"));
        boolean noBurnAlert = Boolean.TRUE.equals(signals.get("noBurnAlert"));

        int score = 0;
        score += budgetOk ? 30 : 0;
        score += p99Ok ? 20 : 0;
        score += noBurnAlert ? 15 : 0;
        score += noDrift ? 15 : 0;
        score += drillsOk ? 10 : 0;
        score += signaturesOk ? 5 : 0;
        score += traceCovered ? 5 : 0;

        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("score", score);
        out.put("max", 100);
        return out;
    }

    public Level level(int score) {
        if (score >= 85) {
            return Level.HEALTHY;
        }
        if (score >= 60) {
            return Level.AT_RISK;
        }
        return Level.CRITICAL;
    }
}
