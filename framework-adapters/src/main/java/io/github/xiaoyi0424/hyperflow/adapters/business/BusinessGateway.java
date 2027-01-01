package io.github.xiaoyi0424.hyperflow.adapters.business;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.action.crud.PayloadValidator;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 业务网关：业务动作访问「受治理数据查询与声明式校验」的统一入口。
 *
 * <p>与 MCP 的 {@code CrudRecordQueryAdapter} 同源（均基于 CrudEngine），
 * 租户/行级/列级权限强制生效：业务代码不直连存储即可完成过滤、排序、分页，
 * 并可直接复用 models.json 声明的 rules 做写入前校验，
 * 无需再手写一遍枚举/长度/范围校验（答题系统实测反馈的两大样板）。
 */
public final class BusinessGateway {
    private final ExecutionPlanStore planStore;
    private final CrudEngine engine;

    public BusinessGateway(ExecutionPlanStore planStore, CrudEngine engine) {
        this.planStore = Objects.requireNonNull(planStore, "planStore");
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** 无条件受治理查询：自动注入租户/行级/列级权限与脱敏投影。 */
    public List<Map<String, Object>> list(String modelName, BizContext ctx) {
        return engine.list(plan(modelName), ctx);
    }

    /** 条件查询：等值过滤 + 排序 + 分页，权限过滤先行。 */
    public RecordQueryResult query(String modelName, RecordQuery query, BizContext ctx) {
        return engine.query(plan(modelName), query, ctx);
    }

    /** 单条受治理查询：越权或不存在的记录一律返回空。 */
    public Optional<Map<String, Object>> findById(String modelName, Object id, BizContext ctx) {
        return engine.findById(plan(modelName), id, ctx);
    }

    /** 声明式规则校验：必填/类型/未知字段/范围/枚举/长度/正则，业务动作写入前复用。 */
    public void validate(String modelName, Map<String, Object> payload) {
        PayloadValidator.validate(plan(modelName), payload);
    }

    /** 取模型的编译执行计划（只读）。 */
    public ExecutionPlan plan(String modelName) {
        return planStore.latest(modelName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown model: " + modelName));
    }
}
