package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 9 · 多窗口错误预算燃烧率告警。
 *
 * <p>按短/长窗口估算错误预算消耗速率（burn rate = 实际错误率 / 预算错误率），
 * 在预算真正耗尽前提前触发快燃烧（页面级告警）与慢燃烧（工单级告警），
 * 供 ErrorBudgetGate 与值班 Runbook 消费。
 */
public final class BurnRateDetector {
    private final double budgetErrorRate;
    private final double fastBurnThreshold;
    private final double slowBurnThreshold;
    private final Map<String, Double> windows = new LinkedHashMap<>();

    public BurnRateDetector(double availabilityTarget, double fastBurnThreshold, double slowBurnThreshold) {
        if (availabilityTarget <= 0 || availabilityTarget > 1
                || fastBurnThreshold < 1 || slowBurnThreshold < 1 || fastBurnThreshold < slowBurnThreshold) {
            throw new IllegalArgumentException("invalid burn rate config");
        }
        this.budgetErrorRate = 1 - availabilityTarget;
        this.fastBurnThreshold = fastBurnThreshold;
        this.slowBurnThreshold = slowBurnThreshold;
    }

    /** 计算某窗口的燃烧率并登记：errorRate / budgetErrorRate。 */
    public double observeWindow(String windowName, long requests, long errors) {
        if (requests <= 0) {
            throw new IllegalArgumentException("requests must be positive");
        }
        double burnRate = (errors / (double) requests) / budgetErrorRate;
        windows.put(windowName, burnRate);
        return burnRate;
    }

    public List<String> alerts() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : windows.entrySet()) {
            if (e.getValue() >= fastBurnThreshold) {
                out.add("FAST_BURN:" + e.getKey());
            } else if (e.getValue() >= slowBurnThreshold) {
                out.add("SLOW_BURN:" + e.getKey());
            }
        }
        return List.copyOf(out);
    }
}
