package io.github.xiaoyi0424.hyperflow.metadata.store;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;

import java.util.Collection;
import java.util.Optional;

/**
 * 执行计划存储：本地缓存 + Fail-static。
 * 远端元数据服务不可用时，返回本地最近一次已知良好版本，而非让服务崩溃。
 */
public interface ExecutionPlanStore {
    void put(ExecutionPlan plan);

    Optional<ExecutionPlan> latest(String modelName);

    /** 当前本地缓存的全部已知良好版本（Fail-static 视图）。 */
    Collection<ExecutionPlan> latestPlans();

    /** 尝试从远端刷新；失败时保留本地版本并返回 false。 */
    boolean refresh(String modelName, RemotePlanProvider remote);

    @FunctionalInterface
    interface RemotePlanProvider {
        ExecutionPlan fetch(String modelName);
    }
}
