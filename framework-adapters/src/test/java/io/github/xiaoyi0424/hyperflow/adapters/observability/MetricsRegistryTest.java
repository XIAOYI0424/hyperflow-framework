package io.github.xiaoyi0424.hyperflow.adapters.observability;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MetricsRegistryTest {

    @Test
    void goldenSignalsAndAlerts() {
        MetricsRegistry metrics = new MetricsRegistry();
        for (int i = 0; i < 100; i++) {
            metrics.record(10, false);
        }
        Map<String, Object> ok = metrics.snapshot();
        assertEquals(100, ((Number) ok.get("traffic")).intValue());
        assertEquals(0, ((Number) ok.get("errors")).intValue());
        assertTrue(((List<?>) ok.get("alerts")).isEmpty());

        for (int i = 0; i < 3; i++) {
            metrics.record(500, true);
        }
        Map<String, Object> degraded = metrics.snapshot();
        assertEquals(103, ((Number) degraded.get("traffic")).intValue());
        assertTrue((Double) degraded.get("errorRate") > 0);
        assertTrue(((Number) degraded.get("p99Ms")).longValue() >= 500);
        assertTrue(((List<?>) degraded.get("alerts")).contains("P99_LATENCY_HIGH"));
    }

    @Test
    void capacityEstimationFromDbAbility() {
        // DB 1000 QPS，写占比 0.2，写放大 2 倍 → 1000 / (0.8 + 0.4) ≈ 833
        assertEquals(833, MetricsRegistry.estimateCapacity(1000, 0.2, 2.0));
        assertEquals(1000, MetricsRegistry.estimateCapacity(1000, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> MetricsRegistry.estimateCapacity(-1, 0.2, 2));
    }
}
