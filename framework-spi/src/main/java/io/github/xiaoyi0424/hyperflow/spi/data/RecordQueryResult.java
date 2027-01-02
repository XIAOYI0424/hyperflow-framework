package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.List;
import java.util.Map;

/**
 * 受治理条件查询结果：{@code total} 为权限过滤与条件过滤后的总数，
 * {@code items} 为当前页（或未分页时的全部）投影记录。
 */
public record RecordQueryResult(long total, List<Map<String, Object>> items) {

    public RecordQueryResult {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
