package io.github.xiaoyi0424.hyperflow.adapters.release;

import java.util.ArrayList;
import java.util.List;

/**
 * 阶段 13 · 回滚计划生成：依据已完成的晋级历史（环境顺序 + 版本）
 * 逆序生成回滚步骤与检查点，确保故障恢复可预期、可审计。
 */
public final class RollbackPlanner {
    public record Checkpoint(String environment, String fromVersion, String toVersion) {
    }

    public record RollbackPlan(String releaseId, List<Checkpoint> steps) {
        public RollbackPlan {
            steps = List.copyOf(steps);
        }
    }

    /** 依据「环境 → 当前版本」的发布记录，逆序生成回滚到上一版本的检查点列表。 */
    public RollbackPlan plan(String releaseId, List<String> envOrder,
                             java.util.Map<String, String> currentVersions,
                             java.util.Map<String, String> previousVersions) {
        List<Checkpoint> steps = new ArrayList<>();
        for (int i = envOrder.size() - 1; i >= 0; i--) {
            String env = envOrder.get(i);
            if (!currentVersions.containsKey(env)) {
                continue;
            }
            String current = currentVersions.get(env);
            String previous = previousVersions == null ? null : previousVersions.get(env);
            steps.add(new Checkpoint(env, current, previous == null ? "NONE" : previous));
        }
        return new RollbackPlan(releaseId, steps);
    }
}
