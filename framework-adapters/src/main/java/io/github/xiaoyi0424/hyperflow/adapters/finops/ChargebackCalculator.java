package io.github.xiaoyi0424.hyperflow.adapters.finops;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 15 · 成本分摊计算：按单价把租户用量折算为成本，并把共享资源成本
 * 按各租户用量占比分摊，保证账单可解释、可按租户归属。
 */
public final class ChargebackCalculator {
    public record Rates(double perRequest, double perStorageMb, double perComputeMs) {
        public Rates {
            if (perRequest < 0 || perStorageMb < 0 || perComputeMs < 0) {
                throw new IllegalArgumentException("rates must be >= 0");
            }
        }
    }

    private final Rates rates;

    public ChargebackCalculator(Rates rates) {
        this.rates = rates;
    }

    public double directCost(UsageMeter.Usage usage) {
        return usage.requests() * rates.perRequest()
                + usage.storageMb() * rates.perStorageMb()
                + usage.computeMs() * rates.perComputeMs();
    }

    /**
     * 共享成本分摊：按各租户用量占全部用量的比例分摊 totalSharedCost。
     * 用量为 0 时退化为按租户数均分。
     */
    public Map<String, Double> allocateShared(double totalSharedCost, Map<String, Long> tenantUsages) {
        Map<String, Double> allocation = new LinkedHashMap<>();
        long total = tenantUsages.values().stream().mapToLong(Long::longValue).sum();
        if (tenantUsages.isEmpty()) {
            return allocation;
        }
        if (total <= 0) {
            double equal = totalSharedCost / tenantUsages.size();
            for (String tenant : tenantUsages.keySet()) {
                allocation.put(tenant, equal);
            }
            return allocation;
        }
        for (Map.Entry<String, Long> e : tenantUsages.entrySet()) {
            allocation.put(e.getKey(), totalSharedCost * e.getValue() / total);
        }
        return allocation;
    }
}
