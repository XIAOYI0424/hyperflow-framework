package io.github.xiaoyi0424.hyperflow.adapters.finops;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Stage15CostGovernanceTest {

    @Test
    void usageMeterAggregatesPerModuleAndTenant() {
        UsageMeter meter = new UsageMeter();
        meter.recordRequest("t1", "order", 100);
        meter.recordRequest("t1", "order", 50);
        meter.recordStorage("t1", "order", 200);
        meter.recordCompute("t1", "billing", 300);
        meter.recordRequest("t2", "order", 10);

        UsageMeter.Usage order = meter.usage("t1", "order");
        assertEquals(150, order.requests());
        assertEquals(200, order.storageMb());
        assertEquals(0, order.computeMs());

        UsageMeter.Usage tenant = meter.tenantUsage("t1");
        assertEquals(150, tenant.requests());
        assertEquals(200, tenant.storageMb());
        assertEquals(300, tenant.computeMs());
        assertEquals(3, meter.snapshot().size());
    }

    @Test
    void quotaManagerFailsClosedAndBlocksExceeded() {
        ResourceQuotaManager manager = new ResourceQuotaManager();
        manager.register(new ResourceQuotaManager.Quota("t1", 1000, 100, 10_000));
        assertTrue(manager.check(new UsageMeter.Usage("t1", "order", 500, 50, 5_000)).allowed());

        ResourceQuotaManager.Decision exceeded = manager.check(
                new UsageMeter.Usage("t1", "order", 1200, 150, 20_000));
        assertFalse(exceeded.allowed());
        assertEquals(3, exceeded.exceeded().size());
        assertTrue(exceeded.exceeded().stream().anyMatch(s -> s.startsWith("REQUESTS:")));
        assertTrue(exceeded.exceeded().stream().anyMatch(s -> s.startsWith("STORAGE:")));
        assertTrue(exceeded.exceeded().stream().anyMatch(s -> s.startsWith("COMPUTE:")));

        assertFalse(manager.check(new UsageMeter.Usage("unknown", "order", 1, 1, 1)).allowed(),
                "未登记配额默认拒绝（fail-closed）");
        assertThrows(IllegalArgumentException.class, () -> manager.register(
                new ResourceQuotaManager.Quota("t2", -1, 0, 0)));
    }

    @Test
    void chargebackCalculatesDirectAndSplitsSharedCosts() {
        ChargebackCalculator calc = new ChargebackCalculator(new ChargebackCalculator.Rates(0.01, 0.5, 0.001));
        assertEquals(0.01 * 100 + 0.5 * 20 + 0.001 * 1000,
                calc.directCost(new UsageMeter.Usage("t1", "order", 100, 20, 1000)), 1e-9);

        Map<String, Double> shared = calc.allocateShared(300.0, Map.of("t1", 100L, "t2", 200L));
        assertEquals(100.0, shared.get("t1"), 1e-9);
        assertEquals(200.0, shared.get("t2"), 1e-9);

        Map<String, Double> equalSplit = calc.allocateShared(100.0, Map.of("t1", 0L, "t2", 0L));
        assertEquals(50.0, equalSplit.get("t1"), 1e-9, "零用量退化为均分");
    }

    @Test
    void budgetAlertLevelsAndFreeze() {
        BudgetAlertEngine engine = new BudgetAlertEngine(0.8, 0.95);
        assertEquals(BudgetAlertEngine.Level.NORMAL, engine.evaluate(50, 100));
        assertEquals(BudgetAlertEngine.Level.WARN, engine.evaluate(85, 100));
        assertEquals(BudgetAlertEngine.Level.CRITICAL, engine.evaluate(96, 100));
        assertEquals(BudgetAlertEngine.Level.EXCEEDED, engine.evaluate(100, 100));
        assertTrue(engine.shouldFreeze(101, 100));
        assertThrows(IllegalArgumentException.class, () -> engine.evaluate(10, 0));
        assertThrows(IllegalArgumentException.class, () -> new BudgetAlertEngine(0.9, 0.8));
    }

    @Test
    void costReportAggregatesAndFlagsOverBudget() {
        CostAllocationReporter reporter = new CostAllocationReporter();
        BudgetAlertEngine alerts = new BudgetAlertEngine(0.8, 0.95);
        Map<String, Object> report = reporter.build(LocalDate.of(2026, 12, 31),
                List.of(new CostAllocationReporter.TenantCost("t1", 400, 50, 450),
                        new CostAllocationReporter.TenantCost("t2", 100, 20, 120)),
                Map.of("t1", 500.0, "t2", 100.0), alerts);
        assertEquals(570.0, (Double) report.get("totalCost"), 1e-9);
        assertEquals(500.0, (Double) report.get("totalDirectCost"), 1e-9);
        assertEquals(70.0, (Double) report.get("totalSharedCost"), 1e-9);
        assertEquals(List.of("t2"), report.get("overBudgetTenants"));
        List<?> entries = (List<?>) report.get("entries");
        assertEquals(2, entries.size());
        Map<?, ?> t1 = (Map<?, ?>) entries.get(0);
        assertEquals("WARN", t1.get("budgetLevel"));
    }
}
