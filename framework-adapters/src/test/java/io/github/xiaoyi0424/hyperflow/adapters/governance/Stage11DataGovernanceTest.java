package io.github.xiaoyi0424.hyperflow.adapters.governance;

import io.github.xiaoyi0424.hyperflow.adapters.governance.DataMaskingPolicy.DataLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Stage11DataGovernanceTest {

    @Test
    void maskingAppliesByDataLevel() {
        DataMaskingPolicy policy = new DataMaskingPolicy();
        Map<String, Object> masked = policy.mask(
                Map.of("name", "Alice", "phone", "13812345678", "idCard", "110101199001011234", "note", "hi"),
                Map.of("name", DataLevel.PUBLIC, "phone", DataLevel.SENSITIVE,
                        "idCard", DataLevel.SECRET, "note", DataLevel.INTERNAL));
        assertEquals("Alice", masked.get("name"), "公开数据不脱敏");
        assertEquals("138****78", masked.get("phone"));
        assertEquals("******", masked.get("idCard"), "SECRET 完全隐藏");
        assertEquals("hi", masked.get("note"), "默认 INTERNAL 不脱敏");
    }

    @Test
    void retentionPolicyArchivesOrPurgesByAge() {
        DataRetentionPolicy policy = new DataRetentionPolicy();
        policy.addRule(DataLevel.SENSITIVE, 30, DataRetentionPolicy.Action.ARCHIVE);
        policy.addRule(DataLevel.PUBLIC, 365, DataRetentionPolicy.Action.PURGE);
        Instant now = Instant.now();
        Instant old = now.minus(40, ChronoUnit.DAYS);
        Instant fresh = now.minus(10, ChronoUnit.DAYS);

        assertEquals(DataRetentionPolicy.Action.ARCHIVE,
                policy.actionFor(DataLevel.SENSITIVE, old, now).orElseThrow());
        assertTrue(policy.actionFor(DataLevel.SENSITIVE, fresh, now).isEmpty());
        assertEquals(DataRetentionPolicy.Action.PURGE,
                policy.actionFor(DataLevel.PUBLIC, now.minus(400, ChronoUnit.DAYS), now).orElseThrow());
        assertThrows(IllegalArgumentException.class,
                () -> policy.addRule(DataLevel.INTERNAL, -1, DataRetentionPolicy.Action.ARCHIVE));
    }

    @Test
    void queryPlanAnalyzerFlagsFullScanAndHighCost() {
        QueryPlanAnalyzer analyzer = new QueryPlanAnalyzer();
        QueryPlanAnalyzer.QueryPlan good = new QueryPlanAnalyzer.QueryPlan(
                "select * from t_order where id = ?", QueryPlanAnalyzer.ScanType.PRIMARY_KEY_LOOKUP,
                true, 1, 10);
        assertTrue(analyzer.analyze(good).acceptable());
        assertEquals("OK", analyzer.explain(good).get("suggestion"));

        QueryPlanAnalyzer.QueryPlan bad = new QueryPlanAnalyzer.QueryPlan(
                "select * from t_order where status = ?", QueryPlanAnalyzer.ScanType.FULL_SCAN,
                false, 50000, 8000);
        QueryPlanAnalyzer.Analysis analysis = analyzer.analyze(bad);
        assertFalse(analysis.acceptable());
        assertTrue(analysis.warnings().contains("FULL_TABLE_SCAN"));
        assertTrue(analysis.warnings().contains("FILTER_COLUMN_NOT_INDEXED"));
        assertTrue(analysis.warnings().contains("HIGH_ROW_COUNT"));
        assertTrue(analysis.warnings().contains("HIGH_COST"));
        assertEquals("ADD_INDEX", analyzer.explain(bad).get("suggestion"));
    }

    @Test
    void adaptiveTunerTightensRelaxesAndRespectsBounds() {
        AdaptiveRateTuner tuner = new AdaptiveRateTuner(1000, 100, 2000, 100, 0.2);
        assertEquals("HOLD", tuner.advise(0.005, 150, 0.6).action());

        AdaptiveRateTuner.TuningAdvice relax = tuner.advise(0.0001, 50, 0.2);
        assertEquals("RELAX", relax.action());
        assertEquals(1200, relax.targetQps(), 1e-6);
        assertEquals(101, relax.targetBulkhead());
        assertTrue(tuner.apply(relax));
        assertEquals(1200, tuner.currentQps(), 1e-6);

        AdaptiveRateTuner.TuningAdvice tighten = tuner.advise(0.05, 300, 0.95);
        assertEquals("TIGHTEN", tighten.action());
        assertEquals(960, tighten.targetQps(), 1e-6);
        assertEquals(80, tighten.targetBulkhead(), "101 收紧为 floor(101*0.8)=80");
    }

    @Test
    void capacityForecasterPredictsGrowingTrend() {
        CapacityForecaster forecaster = new CapacityForecaster();
        forecaster.recordQps(100);
        forecaster.recordQps(120);
        forecaster.recordQps(140);
        Map<String, Object> result = forecaster.forecast(2, 1.5);
        assertEquals(180.0, (Double) result.get("predictedQps"), 1e-6);
        assertEquals(270.0, (Double) result.get("recommendedCapacityQps"), 1e-6);
        assertEquals("GROWING", result.get("trend"));
        assertEquals("SCALE_OUT", result.get("action"));
        assertThrows(IllegalArgumentException.class, () -> new CapacityForecaster().forecast(1, 1.5));
    }
}
