package io.github.xiaoyi0424.hyperflow.adapters.release;

import io.github.xiaoyi0424.hyperflow.adapters.slo.CanaryReleaseController;
import io.github.xiaoyi0424.hyperflow.adapters.slo.ErrorBudgetGate;
import io.github.xiaoyi0424.hyperflow.adapters.slo.ReleaseReadinessCheck;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 A · 发布编排协调器：把阶段 8/9/13 的独立内核串成主链路——
 * 准入检查（ReleaseReadinessCheck）→ 灰度放量与自动回滚（CanaryReleaseController + ErrorBudgetGate）
 * → 多环境晋级（ReleaseOrchestrator + EnvironmentTopology）→ 发布审计归档（ReleaseAuditLog）。
 *
 * <p>只做门禁判定与编排决策，不修改业务代码、不绕过错误预算与人工审批。
 */
public final class ReleaseCoordinator {
    public record Result(boolean released, CanaryReleaseController.Phase canaryPhase,
                         String currentEnvironment, List<String> steps) {
        public Result {
            steps = List.copyOf(steps);
        }
    }

    private final EnvironmentTopology topology;
    private final ErrorBudgetGate gate;
    private final CanaryReleaseController canary;
    private final ReleaseReadinessCheck readiness;
    private final ReleaseAuditLog audit;

    public ReleaseCoordinator(EnvironmentTopology topology, ErrorBudgetGate gate,
                              CanaryReleaseController canary, ReleaseReadinessCheck readiness,
                              ReleaseAuditLog audit) {
        this.topology = topology;
        this.gate = gate;
        this.canary = canary;
        this.readiness = readiness;
        this.audit = audit;
    }

    /**
     * 执行一次发布编排。
     *
     * @param releaseId      发布单号
     * @param metrics        黄金四指标快照
     * @param drillsPassed   混沌演练是否通过
     * @param signaturesValid 插件签名是否有效
     * @param envGate        各环境晋级门禁（null 表示全部放行）
     */
    public Result coordinate(String releaseId, Map<String, Object> metrics,
                             boolean drillsPassed, boolean signaturesValid,
                             ReleaseOrchestrator.Gate envGate) {
        List<String> steps = new ArrayList<>();
        List<ReleaseReadinessCheck.CheckItem> items =
                readiness.evaluate(metrics, drillsPassed, signaturesValid);
        boolean ready = readiness.ready(items);
        audit.append(releaseId, "GLOBAL", "READINESS", ready ? "PASSED" : "REJECTED");
        steps.add("READINESS:" + (ready ? "PASSED" : "REJECTED"));
        if (!ready) {
            return new Result(false, canary.phase(), "NONE", steps);
        }

        CanaryReleaseController.Phase phase = canary.startCanary(metrics);
        audit.append(releaseId, "GLOBAL", "CANARY_START", phase.name());
        steps.add("CANARY_START:" + phase);
        if (phase == CanaryReleaseController.Phase.ROLLED_BACK) {
            audit.append(releaseId, "GLOBAL", "ROLLBACK", "canary-start-budget-exhausted");
            return new Result(false, phase, "NONE", steps);
        }
        for (int i = 0; i < 8 && canary.phase() != CanaryReleaseController.Phase.STABLE
                && canary.phase() != CanaryReleaseController.Phase.ROLLED_BACK; i++) {
            phase = canary.step(metrics);
            steps.add("CANARY_STEP:" + phase);
            audit.append(releaseId, "GLOBAL", "CANARY_STEP", phase.name());
        }
        if (canary.phase() != CanaryReleaseController.Phase.STABLE) {
            audit.append(releaseId, "GLOBAL", "ROLLBACK", "canary-not-stable:" + canary.phase());
            return new Result(false, phase, "NONE", steps);
        }

        ReleaseOrchestrator orchestrator = new ReleaseOrchestrator(topology);
        ReleaseOrchestrator.Gate gateFn = env -> envGate == null || envGate.allow(env);
        int guard = topology.environments().size() + 1;
        while (guard-- > 0 && !topology.promotionPath(orchestrator.current()).isEmpty()) {
            ReleaseOrchestrator.Outcome outcome = orchestrator.promote(gateFn);
            if (outcome != ReleaseOrchestrator.Outcome.PROMOTED) {
                audit.append(releaseId, "GLOBAL", "PROMOTE_BLOCKED", "gate rejected at "
                        + (orchestrator.current() == null ? "NONE" : orchestrator.current()));
                steps.add("PROMOTE_BLOCKED:" + orchestrator.current());
                return new Result(false, canary.phase(),
                        orchestrator.current() == null ? "NONE" : orchestrator.current(), steps);
            }
            audit.append(releaseId, orchestrator.current(), "PROMOTED", "gate passed");
            steps.add("PROMOTED:" + orchestrator.current());
        }
        boolean allPromoted = !topology.environments().isEmpty()
                && topology.environments().get(topology.environments().size() - 1).equals(orchestrator.current());
        if (allPromoted) {
            audit.append(releaseId, "GLOBAL", "RELEASE_COMPLETE", "all environments promoted");
            steps.add("RELEASE_COMPLETE");
        }
        return new Result(allPromoted, canary.phase(), orchestrator.current(), steps);
    }

    public ReleaseAuditLog audit() {
        return audit;
    }

    public ErrorBudgetGate gate() {
        return gate;
    }
}
