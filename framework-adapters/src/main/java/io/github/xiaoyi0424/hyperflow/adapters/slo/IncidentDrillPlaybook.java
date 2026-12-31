package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 10 · 应急演练剧本：把 Runbook（隔离、回滚、补投、恢复）结构化为可执行步骤，
 * 每步记录负责人、耗时与结果并归档，确保应急动作可演练、可审计。
 */
public final class IncidentDrillPlaybook {
    public record Step(String id, String title, String owner, long timeoutMs,
                       boolean rollbackPoint, boolean executed) {
    }

    public record StepResult(String id, boolean ok, String note) {
    }

    private final List<Step> steps = new ArrayList<>();
    private final List<StepResult> results = new ArrayList<>();

    public void addStep(String id, String title, String owner, long timeoutMs, boolean rollbackPoint) {
        steps.add(new Step(id, title, owner, timeoutMs, rollbackPoint, false));
    }

    public List<Step> steps() {
        return List.copyOf(steps);
    }

    /** 按顺序执行剧本步骤；任何一步失败即停止并标记回滚点。 */
    public List<StepResult> execute(java.util.function.Function<Step, Boolean> action) {
        results.clear();
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            boolean ok;
            String note = "OK";
            try {
                ok = Boolean.TRUE.equals(action.apply(step));
            } catch (RuntimeException e) {
                ok = false;
                note = "ERROR:" + e.getClass().getSimpleName();
            }
            results.add(new StepResult(step.id(), ok, note));
            if (!ok) {
                results.add(new StepResult(step.rollbackPoint() ? "ROLLBACK_TRIGGERED:" + step.id()
                        : "HALTED_AT:" + step.id(), false, "fail-stop"));
                break;
            }
        }
        return List.copyOf(results);
    }

    public Map<String, Object> archive(String incidentName) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident", incidentName);
        out.put("stepCount", steps.size());
        out.put("executed", results.size());
        out.put("allOk", !results.isEmpty() && results.stream().allMatch(StepResult::ok));
        return out;
    }

    public List<StepResult> results() {
        return List.copyOf(results);
    }
}
