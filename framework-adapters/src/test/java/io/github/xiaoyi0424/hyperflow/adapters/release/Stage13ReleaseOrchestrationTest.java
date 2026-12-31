package io.github.xiaoyi0424.hyperflow.adapters.release;

import io.github.xiaoyi0424.hyperflow.adapters.architecture.DependencyGraph;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Stage13ReleaseOrchestrationTest {

    private static EnvironmentTopology topology() {
        return new EnvironmentTopology(List.of("DEV", "STAGING", "CANARY", "PROD"));
    }

    @Test
    void topologyValidatesPromotionOrder() {
        EnvironmentTopology t = topology();
        assertTrue(t.canPromote(null, "DEV"));
        assertFalse(t.canPromote(null, "PROD"));
        assertTrue(t.canPromote("DEV", "STAGING"));
        assertFalse(t.canPromote("DEV", "CANARY"), "禁止跨级晋级");
        assertEquals(List.of("STAGING", "CANARY", "PROD"), t.promotionPath("DEV"));
        assertThrows(IllegalArgumentException.class, () -> t.indexOf("UNKNOWN"));
    }

    @Test
    void orchestratorPromotesThroughGatesAndRollsBack() {
        ReleaseOrchestrator orchestrator = new ReleaseOrchestrator(topology());
        ReleaseOrchestrator.Gate allowAll = env -> true;
        assertEquals(ReleaseOrchestrator.Outcome.PROMOTED, orchestrator.promote(allowAll));
        assertEquals("DEV", orchestrator.current());
        assertEquals(ReleaseOrchestrator.Outcome.PROMOTED, orchestrator.promote(allowAll));
        assertEquals("STAGING", orchestrator.current());

        // 门禁阻断：停留在 STAGING
        assertEquals(ReleaseOrchestrator.Outcome.BLOCKED, orchestrator.promote(env -> false));
        assertEquals("STAGING", orchestrator.current());

        assertEquals(ReleaseOrchestrator.Outcome.PROMOTED, orchestrator.promote(env -> true));
        assertEquals("CANARY", orchestrator.current());

        assertEquals(ReleaseOrchestrator.Outcome.ROLLED_BACK, orchestrator.rollback());
        assertEquals("STAGING", orchestrator.current(), "回滚到上一环境");

        Map<String, Object> summary = orchestrator.summary();
        assertEquals(3L, summary.get("promotions"));
        assertEquals(1L, summary.get("blocked"));
        assertEquals(1L, summary.get("rollbacks"));
    }

    @Test
    void orchestratorBlocksAtTerminalEnvironment() {
        ReleaseOrchestrator orchestrator = new ReleaseOrchestrator(topology());
        for (int i = 0; i < 4; i++) {
            orchestrator.promote(env -> true);
        }
        assertEquals("PROD", orchestrator.current());
        assertEquals(ReleaseOrchestrator.Outcome.BLOCKED, orchestrator.promote(env -> true));
    }

    @Test
    void changeImpactPropagatesToUpstreamModulesAndTests() {
        DependencyGraph graph = new DependencyGraph()
                .addEdge("action", "metadata")
                .addEdge("metadata", "spi")
                .addEdge("spi", "domain")
                .addEdge("stability", "spi");
        ChangeImpactPropagator propagator = new ChangeImpactPropagator(graph);
        propagator.registerTests("metadata", List.of("MetadataTest"));
        propagator.registerTests("action", List.of("CrudEngineTest"));
        propagator.registerTests("stability", List.of("StabilityPipelineTest"));

        ChangeImpactPropagator.Impact impact = propagator.propagate(Set.of("metadata"));
        assertEquals(Set.of("metadata", "action"), impact.impactedModules());
        assertEquals(Set.of("MetadataTest", "CrudEngineTest"), impact.regressionTests());
        assertEquals(2, propagator.report(Set.of("metadata")).get("impactCount"));
    }

    @Test
    void conflictDetectorFlagsVersionConflictAndOverlap() {
        ReleaseConflictDetector detector = new ReleaseConflictDetector();
        List<ReleaseConflictDetector.Release> releases = List.of(
                new ReleaseConflictDetector.Release("r1", Map.of("order-service", "1.0.0", "auth", "2.0.0")),
                new ReleaseConflictDetector.Release("r2", Map.of("order-service", "1.1.0")));
        ReleaseConflictDetector.Release a = releases.get(0);
        ReleaseConflictDetector.Release b = releases.get(1);
        List<String> conflicts = detector.detect(List.of(a, b));
        assertTrue(conflicts.contains("VERSION_CONFLICT:order-service (1.0.0 vs 1.1.0)"));
        assertTrue(conflicts.contains("MODULE_OVERLAP:order-service (r1 vs r2)"));
        assertTrue(detector.detect(List.of(a)).isEmpty());
        assertEquals(Boolean.TRUE, detector.report(List.of(a, b)).get("hasConflict"));
    }

    @Test
    void rollbackPlannerGeneratesReverseOrderSteps() {
        RollbackPlanner planner = new RollbackPlanner();
        RollbackPlanner.RollbackPlan plan = planner.plan("rel-1",
                List.of("DEV", "STAGING", "CANARY", "PROD"),
                Map.of("DEV", "2.0.0", "STAGING", "2.0.0", "CANARY", "2.0.0"),
                Map.of("DEV", "1.0.0", "STAGING", "1.0.0"));
        assertEquals(List.of(
                new RollbackPlanner.Checkpoint("CANARY", "2.0.0", "NONE"),
                new RollbackPlanner.Checkpoint("STAGING", "2.0.0", "1.0.0"),
                new RollbackPlanner.Checkpoint("DEV", "2.0.0", "1.0.0")), plan.steps());
    }

    @Test
    void auditLogAppendsFiltersAndExports() {
        ReleaseAuditLog log = new ReleaseAuditLog();
        log.append("rel-1", "DEV", "PROMOTED", "gate passed");
        log.append("rel-1", "STAGING", "BLOCKED", "gate rejected");
        log.append("rel-2", "DEV", "ROLLED_BACK", "rolled back");
        assertEquals(2, log.forRelease("rel-1").size());
        assertEquals(2, log.forEnvironment("DEV").size());
        assertEquals(3, log.size());
        Map<String, Object> first = log.export().get(0);
        assertEquals("rel-1", first.get("releaseId"));
        assertNotNull(first.get("timestamp"));
    }
}
