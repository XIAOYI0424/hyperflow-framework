package io.github.xiaoyi0424.hyperflow.adapters.finops;

/**
 * 阶段 15 · 预算预警：按预算阈值对成本进行分级判定，
 * 输出 NORMAL / WARN / CRITICAL / EXCEEDED 供通知与门禁消费。
 */
public final class BudgetAlertEngine {
    public enum Level {
        NORMAL, WARN, CRITICAL, EXCEEDED
    }

    private final double warnRatio;
    private final double criticalRatio;

    public BudgetAlertEngine(double warnRatio, double criticalRatio) {
        if (warnRatio <= 0 || criticalRatio <= warnRatio || criticalRatio > 1) {
            throw new IllegalArgumentException("require 0 < warnRatio < criticalRatio <= 1");
        }
        this.warnRatio = warnRatio;
        this.criticalRatio = criticalRatio;
    }

    public Level evaluate(double spent, double budget) {
        if (budget <= 0 || spent < 0) {
            throw new IllegalArgumentException("budget must be > 0 and spent >= 0");
        }
        double ratio = spent / budget;
        if (ratio >= 1.0) {
            return Level.EXCEEDED;
        }
        if (ratio >= criticalRatio) {
            return Level.CRITICAL;
        }
        if (ratio >= warnRatio) {
            return Level.WARN;
        }
        return Level.NORMAL;
    }

    public boolean shouldFreeze(double spent, double budget) {
        return evaluate(spent, budget) == Level.EXCEEDED;
    }
}
