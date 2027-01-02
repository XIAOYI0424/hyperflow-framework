package io.github.xiaoyi0424.hyperflow.plugins.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 稳定性策略 AI 辅助生成：按预期 QPS、写放大与 SLO 目标推导限流阈值、
 * 舱壁容量与超时预算，并给出容量估算依据。产出只是建议，须经人工 review 后写入策略仓库。
 */
public final class PolicyAdvisor {

    public record Suggestion(
            Map<String, String> policy,
            List<String> rationale,
            long requiredDbQps) {

        public Suggestion {
            policy = policy == null ? Map.of() : Map.copyOf(policy);
            rationale = rationale == null ? List.of() : List.copyOf(rationale);
        }
    }

    /** 与 MetricsRegistry.estimateCapacity 一致的容量换算口径。 */
    public static Suggestion suggest(long expectedQps, double writeRatio,
                                     double writeAmplification, long sloP99Ms) {
        if (expectedQps <= 0 || writeRatio < 0 || writeRatio > 1
                || writeAmplification < 1 || sloP99Ms <= 0) {
            throw new IllegalArgumentException("invalid capacity/SLO parameters");
        }
        double factor = 1 - writeRatio + writeRatio * writeAmplification;
        long requiredDbQps = (long) Math.ceil(expectedQps * factor);
        long rateLimitQps = (long) Math.ceil(expectedQps * 1.5);
        int bulkheadCapacity = Math.max(4, (int) Math.ceil(expectedQps * (sloP99Ms / 1000.0) * 2));
        long bulkheadWaitMs = Math.max(10, sloP99Ms / 4);
        long timeoutBudgetMs = Math.max(10, sloP99Ms * 4 / 5);

        Map<String, String> policy = new LinkedHashMap<>();
        policy.put("rateLimit.stableQps", String.valueOf(rateLimitQps));
        policy.put("rateLimit.warmUpFactor", "3");
        policy.put("rateLimit.warmUpWindowMs", "30000");
        policy.put("bulkhead.maxConcurrentPerGroup", String.valueOf(bulkheadCapacity));
        policy.put("bulkhead.maxWaitMs", String.valueOf(bulkheadWaitMs));
        policy.put("timeout.budgetMs", String.valueOf(timeoutBudgetMs));
        policy.put("circuit.failureThreshold", "5");
        policy.put("circuit.openWindowMs", "10000");

        List<String> rationale = new ArrayList<>();
        rationale.add("限流阈值 = 预期 QPS × 1.5 倍冗余，有界容量快速失败，不排队堆积");
        rationale.add("舱壁容量 = Little's Law(QPS × P99秒) × 2 倍安全系数，按租户隔离");
        rationale.add("超时预算 = SLO P99 × 0.8，保证下游预算早于上游耗尽");
        rationale.add("所需 DB QPS = 前端 QPS × (1 - 写占比 + 写占比 × 写放大) = " + requiredDbQps);
        rationale.add("建议以故障注入清单复验后灰度生效，禁止越过策略仓库直接改代码");
        return new Suggestion(policy, rationale, requiredDbQps);
    }
}
