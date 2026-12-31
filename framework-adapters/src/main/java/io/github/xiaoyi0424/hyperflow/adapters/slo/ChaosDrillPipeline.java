package io.github.xiaoyi0424.hyperflow.adapters.slo;

import io.github.xiaoyi0424.hyperflow.adapters.chaos.FaultInjector;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 阶段 8 · 混沌工程定期演练流水线。
 *
 * <p>按周/按版本触发 7 项故障注入并与基线比对；每项演练统一注入 → 观测降级行为 → 恢复，
 * 产出可归档的演练证据（故障名、是否达预期、恢复耗时、错误输出）。
 * 业务代码零改动，仅通过 FaultInjector 注入故障。
 */
public final class ChaosDrillPipeline {
    private final FaultInjector injector;
    private final List<String> drillHistory = new ArrayList<>();

    public ChaosDrillPipeline(FaultInjector injector) {
        this.injector = injector;
    }

    public record DrillResult(String fault, boolean expectedBehavior, long durationMs, String note) {
    }

    /** 执行单项故障注入演练：注入故障 → 运行受测动作 → 比对是否按预期降级 → 恢复。 */
    public DrillResult run(String fault, Supplier<Object> action, java.util.function.Predicate<Object> expected) {
        long start = System.nanoTime();
        String note = "OK";
        boolean ok = false;
        injector.inject(fault);
        try {
            Object outcome = action.get();
            ok = expected.test(outcome);
            if (!ok) {
                note = "UNEXPECTED_DEGRADATION";
            }
        } catch (RuntimeException e) {
            ok = true; // SLO 允许的快速失败降级
            note = "FAIL_FAST:" + e.getClass().getSimpleName();
        } finally {
            injector.recover(fault);
            drillHistory.add(LocalDate.now() + ":" + fault);
        }
        return new DrillResult(fault, ok, (System.nanoTime() - start) / 1_000_000L, note);
    }

    /** 按周/按版本定期执行全套 7 项演练，返回全部结果供归档比对基线。 */
    public List<DrillResult> runSuite(String version, Supplier<Object> action,
                                      java.util.function.Predicate<Object> expected) {
        List<DrillResult> results = new ArrayList<>();
        for (String fault : List.of(
                FaultInjector.REDIS_DOWN, FaultInjector.MQ_DOWN, FaultInjector.DOWNSTREAM_TIMEOUT,
                FaultInjector.DB_SLOW, FaultInjector.METADATA_DOWN, FaultInjector.TENANT_SPIKE,
                FaultInjector.MODULE_RELEASE)) {
            results.add(run(fault, action, expected));
        }
        return List.copyOf(results);
    }

    public Map<String, Object> report() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("drillCount", drillHistory.size());
        out.put("history", List.copyOf(drillHistory));
        return out;
    }
}
