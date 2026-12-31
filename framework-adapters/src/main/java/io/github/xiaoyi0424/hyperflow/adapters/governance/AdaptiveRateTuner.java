package io.github.xiaoyi0424.hyperflow.adapters.governance;

/**
 * 阶段 11 · 自适应限流调优：依据错误率、P99 与饱和度在上下限内按步长调整
 * 限流 QPS 与舱壁并发，带步长与范围约束防抖动；产出建议须经人工审批后生效。
 */
public final class AdaptiveRateTuner {
    private final double minQps;
    private final double maxQps;
    private final double stepRatio;
    private double currentQps;
    private int currentBulkhead;

    public AdaptiveRateTuner(double initialQps, double minQps, double maxQps,
                             int initialBulkhead, double stepRatio) {
        if (initialQps < minQps || initialQps > maxQps || minQps <= 0 || stepRatio <= 0 || stepRatio >= 1) {
            throw new IllegalArgumentException("invalid tuner config");
        }
        this.currentQps = initialQps;
        this.minQps = minQps;
        this.maxQps = maxQps;
        this.currentBulkhead = Math.max(1, initialBulkhead);
        this.stepRatio = stepRatio;
    }

    /** 根据观测指标给出下一步建议（不自动生效，需人工审批）。 */
    public TuningAdvice advise(double errorRate, long p99Ms, double saturation) {
        boolean degraded = errorRate > 0.01 || p99Ms > 200 || saturation > 0.85;
        boolean healthy = errorRate < 0.001 && p99Ms < 120 && saturation < 0.5;
        double targetQps = currentQps;
        int targetBulkhead = currentBulkhead;
        if (degraded) {
            targetQps = Math.max(minQps, currentQps * (1 - stepRatio));
            targetBulkhead = Math.max(1, (int) Math.floor(currentBulkhead * (1 - stepRatio)));
        } else if (healthy) {
            targetQps = Math.min(maxQps, currentQps * (1 + stepRatio));
            targetBulkhead = currentBulkhead + 1;
        }
        return new TuningAdvice(targetQps, targetBulkhead, degraded ? "TIGHTEN"
                : healthy ? "RELAX" : "HOLD");
    }

    /** 人工审批后应用建议，返回是否发生变化。 */
    public boolean apply(TuningAdvice advice) {
        boolean changed = advice.targetQps() != currentQps || advice.targetBulkhead() != currentBulkhead;
        currentQps = advice.targetQps();
        currentBulkhead = advice.targetBulkhead();
        return changed;
    }

    public double currentQps() {
        return currentQps;
    }

    public int currentBulkhead() {
        return currentBulkhead;
    }

    public record TuningAdvice(double targetQps, int targetBulkhead, String action) {
    }
}
