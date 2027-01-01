package io.github.xiaoyi0424.hyperflow.spi.data;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

import java.util.List;
import java.util.Map;

/**
 * 受治理的数据查询端口：由宿主基于 CrudEngine + ExecutionPlanStore 实现，
 * 强制注入租户/行级/列级权限，MCP 查询工具不得直连存储。
 */
public interface RecordQueryPort {
    List<Map<String, Object>> query(String modelName, BizContext context);

    /**
     * 受治理条件查询：等值过滤 + 排序 + 分页。
     * 权限过滤先行，条件只能缩小范围；默认不支持，由宿主适配器基于 CrudEngine 实现。
     */
    default RecordQueryResult query(String modelName, RecordQuery query, BizContext context) {
        throw new UnsupportedOperationException("Conditional query not supported by this RecordQueryPort");
    }
}
