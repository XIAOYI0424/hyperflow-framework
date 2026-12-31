package io.github.xiaoyi0424.hyperflow.adapters.finops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 15 · 资源配额管理：按租户登记配额上限（请求数/存储/计算），
 * 超额即 fail-closed 拦截并记录，避免单租户耗尽共享资源。
 */
public final class ResourceQuotaManager {
    public record Quota(String tenantId, long maxRequests, long maxStorageMb, long maxComputeMs) {
    }

    public record Decision(boolean allowed, List<String> exceeded) {
    }

    private final Map<String, Quota> quotas = new LinkedHashMap<>();

    public void register(Quota quota) {
        if (quota.maxRequests() < 0 || quota.maxStorageMb() < 0 || quota.maxComputeMs() < 0) {
            throw new IllegalArgumentException("quota limits must be >= 0");
        }
        quotas.put(quota.tenantId(), quota);
    }

    /** 依据当前用量判定是否放行；未登记配额的租户默认拒绝（fail-closed）。 */
    public Decision check(UsageMeter.Usage usage) {
        Quota q = quotas.get(usage.tenantId());
        if (q == null) {
            return new Decision(false, List.of("NO_QUOTA_REGISTERED:" + usage.tenantId()));
        }
        List<String> exceeded = new ArrayList<>();
        if (usage.requests() >= q.maxRequests()) {
            exceeded.add("REQUESTS:" + usage.requests() + ">=" + q.maxRequests());
        }
        if (usage.storageMb() >= q.maxStorageMb()) {
            exceeded.add("STORAGE:" + usage.storageMb() + ">=" + q.maxStorageMb());
        }
        if (usage.computeMs() >= q.maxComputeMs()) {
            exceeded.add("COMPUTE:" + usage.computeMs() + ">=" + q.maxComputeMs());
        }
        return new Decision(exceeded.isEmpty(), List.copyOf(exceeded));
    }

    public Quota quota(String tenantId) {
        return quotas.get(tenantId);
    }
}
