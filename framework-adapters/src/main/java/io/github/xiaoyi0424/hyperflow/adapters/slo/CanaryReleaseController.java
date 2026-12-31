package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 9 · 灰度放量 / 自动回滚状态机。
 *
 * <p>状态流转：STABLE → CANARY(10%) → RAMP(30%→100%) → STABLE，
 * 任一步依据 {@link ErrorBudgetGate} 冻结判据或指标快照拒绝放量并秒级回滚到 STABLE。
 * 决策只做「放量/回滚/拒绝」判定，不改业务代码、不绕过人工 review 与错误预算门禁。
 */
public final class CanaryReleaseController {
    public enum Phase {
        STABLE, CANARY, RAMP, ROLLED_BACK
    }

    private final ErrorBudgetGate gate;
    private final List<Integer> rampSteps;
    private Phase phase = Phase.STABLE;
    private int weight = 0;
    private final List<String> decisions = new ArrayList<>();

    public CanaryReleaseController(ErrorBudgetGate gate, List<Integer> rampSteps) {
        this.gate = gate;
        this.rampSteps = List.copyOf(rampSteps);
    }

    /** 启动灰度：从首步权重开始。 */
    public Phase startCanary(Map<String, Object> metrics) {
        gate.observe(metrics);
        if (!gate.allows(ErrorBudgetGate.ReleaseClass.FEATURE)) {
            return rollback("budget-exhausted-at-start");
        }
        phase = Phase.CANARY;
        weight = rampSteps.isEmpty() ? 10 : rampSteps.get(0);
        decisions.add("CANARY:" + weight);
        return phase;
    }

    /** 按当前指标决定下一步放量或回滚。 */
    public Phase step(Map<String, Object> metrics) {
        if (phase == Phase.STABLE || phase == Phase.ROLLED_BACK) {
            return phase;
        }
        gate.observe(metrics);
        if (!gate.allows(ErrorBudgetGate.ReleaseClass.FEATURE)) {
            return rollback("budget-exhausted");
        }
        int idx = rampSteps.indexOf(weight);
        int next = idx + 1;
        if (next >= rampSteps.size()) {
            phase = Phase.STABLE;
            weight = 0;
            decisions.add("PROMOTED:100");
            return phase;
        }
        phase = Phase.RAMP;
        weight = rampSteps.get(next);
        decisions.add("RAMP:" + weight);
        return phase;
    }

    public Phase rollback(String reason) {
        phase = Phase.ROLLED_BACK;
        weight = 0;
        decisions.add("ROLLBACK:" + reason);
        return phase;
    }

    public Phase phase() {
        return phase;
    }

    public int grayWeight() {
        return weight;
    }

    public List<String> decisions() {
        return List.copyOf(decisions);
    }
}
