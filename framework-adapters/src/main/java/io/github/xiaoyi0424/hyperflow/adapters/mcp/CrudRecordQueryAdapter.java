package io.github.xiaoyi0424.hyperflow.adapters.mcp;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryPort;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * MCP 数据查询适配器：复用 CrudEngine 的租户/行级/列级权限过滤，
 * 保证 Agent 只能读到调用者自身有权访问的数据。
 */
public final class CrudRecordQueryAdapter implements RecordQueryPort {
    private final ExecutionPlanStore planStore;
    private final CrudEngine crudEngine;

    public CrudRecordQueryAdapter(ExecutionPlanStore planStore, CrudEngine crudEngine) {
        this.planStore = Objects.requireNonNull(planStore, "planStore");
        this.crudEngine = Objects.requireNonNull(crudEngine, "crudEngine");
    }

    @Override
    public List<Map<String, Object>> query(String modelName, BizContext context) {
        return crudEngine.list(plan(modelName), context);
    }

    @Override
    public RecordQueryResult query(String modelName, RecordQuery query, BizContext context) {
        return crudEngine.query(plan(modelName), query, context);
    }

    private ExecutionPlan plan(String modelName) {
        return planStore.latest(modelName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown model: " + modelName));
    }
}
