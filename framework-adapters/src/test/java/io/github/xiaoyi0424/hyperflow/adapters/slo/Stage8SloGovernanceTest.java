package io.github.xiaoyi0424.hyperflow.adapters.slo;

import io.github.xiaoyi0424.hyperflow.adapters.chaos.FaultInjector;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Stage8SloGovernanceTest {

    @Test
    void errorBudgetFreezesFeatureReleaseButAllowsStabilityFix() {
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        gate.observe(Map.of("traffic", 10000, "errors", 0, "p99Ms", 50));
        assertTrue(gate.allows(ErrorBudgetGate.ReleaseClass.FEATURE));

        gate.observe(Map.of("traffic", 10000, "errors", 50, "p99Ms", 50));
        assertFalse(gate.allows(ErrorBudgetGate.ReleaseClass.FEATURE), "错误预算耗尽冻结功能发布");
        assertTrue(gate.freezeReasons().contains("ERROR_BUDGET_EXHAUSTED"));
        assertTrue(gate.allows(ErrorBudgetGate.ReleaseClass.STABILITY_FIX), "稳定性修复始终放行");

        gate.observe(Map.of("traffic", 10000, "errors", 0, "p99Ms", 350));
        assertTrue(gate.freezeReasons().contains("P99_SLO_VIOLATION"));
    }

    @Test
    void chaosDrillSuiteRunsAllSevenFaultsAndRestores() {
        FaultInjector injector = new FaultInjector();
        ChaosDrillPipeline pipeline = new ChaosDrillPipeline(injector);
        List<String> seen = new java.util.ArrayList<>();
        List<ChaosDrillPipeline.DrillResult> results = pipeline.runSuite("v4.0",
                () -> {
                    seen.add("ran");
                    return "degraded";
                },
                "degraded"::equals);
        assertEquals(7, results.size());
        assertTrue(results.stream().allMatch(ChaosDrillPipeline.DrillResult::expectedBehavior));
        assertEquals(7, seen.size());
        assertEquals(7, ((Number) pipeline.report().get("drillCount")).intValue());
        assertFalse(injector.active(FaultInjector.REDIS_DOWN), "演练后故障已恢复");
    }

    @Test
    void capacityCalibratorAdviceRespectsSafetyFactor() {
        CapacityCalibrator calibrator = new CapacityCalibrator();
        Map<String, Object> advice = calibrator.calibrate(1000, 0.2, 2.0, 0.8);
        assertEquals(833L, advice.get("estimatedFrontendQps"));
        assertEquals(666L, advice.get("safeFrontendQps"));
        assertEquals(200, advice.get("timeoutBudgetMs"));
        assertThrows(IllegalArgumentException.class, () -> calibrator.calibrate(1000, 0.2, 2.0, 1.5));
    }
}
