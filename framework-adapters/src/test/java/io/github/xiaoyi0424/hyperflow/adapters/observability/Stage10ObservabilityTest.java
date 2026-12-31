package io.github.xiaoyi0424.hyperflow.adapters.observability;

import io.github.xiaoyi0424.hyperflow.control.observability.MetricsRegistry;
import io.github.xiaoyi0424.hyperflow.control.slo.GovernanceHealthScore;
import io.github.xiaoyi0424.hyperflow.control.slo.IncidentDrillPlaybook;
import io.github.xiaoyi0424.hyperflow.control.slo.ShadowTrafficComparator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Stage10ObservabilityTest {

    @Test
    void traceRecordsParentChildAndExports() {
        TraceRecorder recorder = new TraceRecorder();
        recorder.record("root", null, "trace-1", "order.create", 30_000_000L, false);
        recorder.record("child-1", "root", "trace-1", "db.insert", 10_000_000L, false);
        recorder.record("child-2", "root", "trace-1", "mq.publish", 5_000_000L, true);
        recorder.record("other", null, "trace-2", "other", 1_000_000L, false);

        assertEquals(3, recorder.trace("trace-1").size(), "按 traceId 聚合");
        assertEquals(1, recorder.trace("trace-2").size());
        assertEquals(4, recorder.spanCount());

        Map<String, Object> child = recorder.export().stream()
                .filter(m -> "child-1".equals(m.get("spanId"))).findFirst().orElseThrow();
        assertEquals("root", child.get("parentSpanId"));
        assertEquals("trace-1", child.get("traceId"));
        assertEquals(10L, child.get("durationMs"));
    }

    @Test
    void prometheusTextExporterRendersGoldenSignals() {
        MetricsRegistry metrics = new MetricsRegistry();
        for (int i = 0; i < 9; i++) {
            metrics.record(10, false);
        }
        metrics.record(500, true); // 10 样本中 1 个慢调用，p99 落在慢区间
        String text = new PrometheusTextExporter().render(metrics.snapshot(), "hyperflow");
        assertTrue(text.contains("# TYPE hyperflow_traffic gauge"));
        assertTrue(text.contains("hyperflow_errors 1.0"));
        assertTrue(text.contains("hyperflow_p99_ms 500.0"));
        assertTrue(text.contains("hyperflow_alerts{alert=\"P99_LATENCY_HIGH\"} 1"));
    }

    @Test
    void shadowComparatorDetectsDivergenceAndBlocksRelease() {
        ShadowTrafficComparator comparator = new ShadowTrafficComparator();
        comparator.compare(Map.of("amount", 10), Map.of("amount", 10));
        comparator.compare(Map.of("amount", 20), Map.of("amount", 20));
        assertTrue(comparator.equivalentWithin(0.0));
        assertEquals(List.of("IDENTICAL"), comparator.verdicts());

        comparator.compare("stable", "candidate");
        assertEquals(1.0 / 3, comparator.diffRate(), 1e-6);
        assertFalse(comparator.equivalentWithin(0.01), "差异率越界拒绝放量");
        assertTrue(comparator.verdicts().get(0).startsWith("DIVERGED:1/3"));
    }

    @Test
    void incidentPlaybookFailStopsAtRollbackPoint() {
        IncidentDrillPlaybook playbook = new IncidentDrillPlaybook();
        playbook.addStep("s1", "隔离失败模块", "sre", 60_000, false);
        playbook.addStep("s2", "一键回滚", "sre", 10_000, true);
        playbook.addStep("s3", "补投 Outbox", "dev", 60_000, false);

        List<IncidentDrillPlaybook.StepResult> ok = playbook.execute(step -> true);
        assertEquals(3, ok.size());
        assertTrue(playbook.archive("mq-down").get("allOk").equals(true));

        List<IncidentDrillPlaybook.StepResult> failed = playbook.execute(step -> !"s2".equals(step.id()));
        assertTrue(failed.stream().anyMatch(r -> r.id().startsWith("ROLLBACK_TRIGGERED:s2")),
                "失败步骤止于回滚点");
        assertEquals(false, playbook.archive("mq-down").get("allOk"));
    }

    @Test
    void healthScoreAndLevel() {
        GovernanceHealthScore scorer = new GovernanceHealthScore();
        int healthy = scorer.score(Map.of(
                "budgetOk", true, "p99Ok", true, "noBurnAlert", true, "noDrift", true,
                "drillsOk", true, "signaturesOk", true, "traceCovered", true)).get("score");
        assertEquals(100, healthy);
        assertEquals(GovernanceHealthScore.Level.HEALTHY, scorer.level(healthy));

        int lowScore = scorer.score(Map.of("budgetOk", true, "p99Ok", true, "noBurnAlert", false,
                "noDrift", false, "drillsOk", false, "signaturesOk", false, "traceCovered", false)).get("score");
        assertEquals(50, lowScore);
        assertEquals(GovernanceHealthScore.Level.CRITICAL, scorer.level(lowScore));

        int critical = scorer.score(Map.of()).get("score");
        assertEquals(0, critical);
        assertEquals(GovernanceHealthScore.Level.CRITICAL, scorer.level(critical));
        assertEquals(GovernanceHealthScore.Level.AT_RISK, scorer.level(75));
    }
}
