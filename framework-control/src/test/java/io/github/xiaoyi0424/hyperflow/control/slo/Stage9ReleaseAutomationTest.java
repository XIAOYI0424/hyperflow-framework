package io.github.xiaoyi0424.hyperflow.control.slo;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Stage9ReleaseAutomationTest {

    private static Map<String, Object> healthy() {
        return Map.of("traffic", 10000, "errors", 0, "p99Ms", 60);
    }

    private static Map<String, Object> degraded() {
        return Map.of("traffic", 10000, "errors", 100, "p99Ms", 60);
    }

    @Test
    void canaryRampsToStableWhenHealthy() {
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        CanaryReleaseController controller = new CanaryReleaseController(gate, List.of(10, 30));
        assertEquals(CanaryReleaseController.Phase.CANARY, controller.startCanary(healthy()));
        assertEquals(10, controller.grayWeight());
        assertEquals(CanaryReleaseController.Phase.RAMP, controller.step(healthy()));
        assertEquals(30, controller.grayWeight());
        assertEquals(CanaryReleaseController.Phase.STABLE, controller.step(healthy()));
        assertEquals(0, controller.grayWeight());
    }

    @Test
    void canaryRollsBackOnBudgetExhaustion() {
        ErrorBudgetGate gate = new ErrorBudgetGate(0.9999, 200, 10000);
        CanaryReleaseController controller = new CanaryReleaseController(gate, List.of(10, 30, 100));
        controller.startCanary(healthy());
        assertEquals(CanaryReleaseController.Phase.ROLLED_BACK, controller.step(degraded()));
        assertEquals(0, controller.grayWeight());
        assertTrue(controller.decisions().stream().anyMatch(d -> d.startsWith("ROLLBACK:")));
    }

    @Test
    void burnRateDetectsFastAndSlowBurn() {
        BurnRateDetector detector = new BurnRateDetector(0.9999, 10, 2);
        // budgetErrorRate = 0.0001；1h 窗口 100/10000=0.01 → burnRate=100（快燃烧）
        assertEquals(100.0, detector.observeWindow("1h", 10000, 100), 1e-6);
        // 24h 窗口 3/10000=0.0003 → burnRate=3（慢燃烧）
        assertEquals(3.0, detector.observeWindow("24h", 10000, 3), 1e-6);
        assertEquals(List.of("FAST_BURN:1h", "SLOW_BURN:24h"), detector.alerts());
    }

    @Test
    void readinessCheckRejectsWhenAnyGateFails() {
        ReleaseReadinessCheck check = new ReleaseReadinessCheck();
        assertTrue(check.ready(check.evaluate(healthy(), true, true)));
        assertFalse(check.ready(check.evaluate(degraded(), true, true)));
        assertFalse(check.ready(check.evaluate(healthy(), false, true)));
        assertFalse(check.ready(check.evaluate(healthy(), true, false)));
    }

    @Test
    void configDriftDetectsMissingModifiedAndUnapproved() {
        ConfigDriftDetector detector = new ConfigDriftDetector();
        detector.adoptBaseline(Map.of("limit", "100", "timeout", "200"));
        List<String> drifts = detector.detect(Map.of("limit", "200", "newKey", "x"));
        assertTrue(drifts.contains("MODIFIED:limit"));
        assertTrue(drifts.contains("MISSING:timeout"));
        assertTrue(drifts.contains("UNAPPROVED:newKey"));
        assertTrue(detector.detect(Map.of("limit", "100", "timeout", "200")).isEmpty());
        detector.adoptBaseline(null);
        assertEquals(List.of("UNAPPROVED:limit"), detector.detect(Map.of("limit", "100")),
                "空基线应把运行配置视为未授权新增，而非裸 NPE");
    }

    @Test
    void complianceReportAggregatesGates() {
        ComplianceReporter reporter = new ComplianceReporter();
        Map<String, Object> ok = reporter.build("v5.0", CanaryReleaseController.Phase.STABLE,
                true, List.of(), List.of(), 7);
        assertEquals(true, ok.get("compliant"));
        Map<String, Object> bad = reporter.build("v5.0", CanaryReleaseController.Phase.ROLLED_BACK,
                true, List.of("FAST_BURN:1h"), List.of("UNAPPROVED:k"), 7);
        assertEquals(false, bad.get("compliant"));
    }
}
