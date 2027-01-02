package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;

/**
 * 查询白名单守卫（补齐阶段 AN）：过滤与排序字段必须声明在模型中，
 * 防止对未声明字段的探测式过滤/排序，并为类型化列存储的 ORDER BY 下推铺路。
 */
final class QueryGuard {

    private QueryGuard() {
    }

    static void validate(ExecutionPlan plan, RecordQuery query) {
        for (String field : query.filters().keySet()) {
            if (!plan.fields().containsKey(field)) {
                throw new IllegalArgumentException("Unknown filter field: " + field);
            }
        }
        for (RecordQuery.Order order : query.orders()) {
            if (!plan.fields().containsKey(order.field())) {
                throw new IllegalArgumentException("Unknown order field: " + order.field());
            }
        }
    }
}
