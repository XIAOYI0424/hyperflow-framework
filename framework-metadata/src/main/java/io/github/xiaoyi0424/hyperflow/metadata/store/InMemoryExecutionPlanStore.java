package io.github.xiaoyi0424.hyperflow.metadata.store;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 本地缓存实现：Fail-static 语义，远端刷新异常时静默保留已验证的本地版本。 */
public final class InMemoryExecutionPlanStore implements ExecutionPlanStore {
    private final Map<String, ExecutionPlan> plans = new ConcurrentHashMap<>();

    @Override
    public void put(ExecutionPlan plan) {
        plans.merge(plan.modelName(), plan,
                (oldPlan, newPlan) -> newPlan.version() >= oldPlan.version() ? newPlan : oldPlan);
    }

    @Override
    public Optional<ExecutionPlan> latest(String modelName) {
        return Optional.ofNullable(plans.get(modelName));
    }

    @Override
    public Collection<ExecutionPlan> latestPlans() {
        return List.copyOf(plans.values());
    }

    @Override
    public boolean refresh(String modelName, RemotePlanProvider remote) {
        try {
            ExecutionPlan fetched = remote.fetch(modelName);
            if (fetched == null) {
                return false;
            }
            put(fetched);
            return true;
        } catch (RuntimeException e) {
            // Fail-static：保留本地已验证版本，不向业务传播元数据服务故障
            return false;
        }
    }
}
