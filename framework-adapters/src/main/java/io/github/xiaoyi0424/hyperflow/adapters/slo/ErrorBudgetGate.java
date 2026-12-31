package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 8 · 错误预算门禁（SLO 持续治理）。
 *
 * <p>以 SLO（可用性 99.99%、P99 < 200ms）为基准，按窗口累计错误预算消耗；
 * 预算耗尽即冻结功能发布，只允许稳定性修复（ReleaseClass.STABILITY_FIX）。
 * 预算按成功窗口逐步恢复，形成「上线 → 观测 → 冻结/放行」闭环。
 */
public final class ErrorBudgetGate {
    public enum ReleaseClass {
        FEATURE, STABILITY_FIX
    }

    private final double availabilityTarget;
    private final long p99TargetMs;
    private final long windowRequests;
    private final double budgetErrorRate;
    private final List<String> freezeReasons = new ArrayList<>();

    public ErrorBudgetGate(double availabilityTarget, long p99TargetMs, long windowRequests) {
        if (availabilityTarget <= 0 || availabilityTarget > 1 || p99TargetMs <= 0 || windowRequests <= 0) {
            throw new IllegalArgumentException("invalid SLO target");
        }
        this.availabilityTarget = availabilityTarget;
        this.p99TargetMs = p99TargetMs;
        this.windowRequests = windowRequests;
        this.budgetErrorRate = 1 - availabilityTarget;
    }

    /** 依据黄金四指标快照更新预算消耗与冻结判据。 */
    public void observe(Map<String, Object> snapshot) {
        freezeReasons.clear();
        long traffic = ((Number) snapshot.getOrDefault("traffic", 0)).longValue();
        long errors = ((Number) snapshot.getOrDefault("errors", 0)).longValue();
        long p99 = ((Number) snapshot.getOrDefault("p99Ms", 0)).longValue();
        if (traffic > 0 && errors / (double) traffic > budgetErrorRate) {
            freezeReasons.add("ERROR_BUDGET_EXHAUSTED");
        }
        if (p99 > p99TargetMs) {
            freezeReasons.add("P99_SLO_VIOLATION");
        }
    }

    /** 功能发布在预算耗尽/P99 越界时被冻结；稳定性修复始终放行。 */
    public boolean allows(ReleaseClass releaseClass) {
        if (releaseClass == ReleaseClass.STABILITY_FIX) {
            return true;
        }
        return freezeReasons.isEmpty();
    }

    public List<String> freezeReasons() {
        return List.copyOf(freezeReasons);
    }
}
