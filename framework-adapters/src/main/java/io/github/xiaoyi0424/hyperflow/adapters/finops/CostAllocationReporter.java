package io.github.xiaoyi0424.hyperflow.adapters.finops;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 15 · 成本归属报告：按租户/模块汇总直接成本与分摊成本，
 * 输出可归档的成本归属摘要与超预算租户清单。
 */
public final class CostAllocationReporter {
    public record TenantCost(String tenantId, double directCost, double sharedCost, double totalCost) {
    }

    public Map<String, Object> build(LocalDate periodStart,
                                     List<TenantCost> tenantCosts,
                                     Map<String, Double> budgets,
                                     BudgetAlertEngine alertEngine) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("periodStart", periodStart.toString());
        double totalCost = 0;
        double totalDirect = 0;
        double totalShared = 0;
        List<Map<String, Object>> entries = new java.util.ArrayList<>();
        List<String> overBudget = new java.util.ArrayList<>();
        for (TenantCost tc : tenantCosts) {
            totalDirect += tc.directCost();
            totalShared += tc.sharedCost();
            totalCost += tc.totalCost();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("tenantId", tc.tenantId());
            entry.put("directCost", round(tc.directCost()));
            entry.put("sharedCost", round(tc.sharedCost()));
            entry.put("totalCost", round(tc.totalCost()));
            Double budget = budgets.get(tc.tenantId());
            if (budget != null && alertEngine != null) {
                BudgetAlertEngine.Level level = alertEngine.evaluate(tc.totalCost(), budget);
                entry.put("budgetLevel", level.name());
                if (level == BudgetAlertEngine.Level.EXCEEDED) {
                    overBudget.add(tc.tenantId());
                }
            }
            entries.add(entry);
        }
        report.put("entries", entries);
        report.put("totalDirectCost", round(totalDirect));
        report.put("totalSharedCost", round(totalShared));
        report.put("totalCost", round(totalCost));
        report.put("overBudgetTenants", overBudget);
        return report;
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
