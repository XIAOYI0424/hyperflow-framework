package io.github.xiaoyi0424.hyperflow.action.crud;

import java.util.List;
import java.util.Map;

/** 分页结果：纯 JDK 数据载体。 */
public record PageResult(List<Map<String, Object>> records, long total, int pageNo, int pageSize) {
    public PageResult {
        records = List.copyOf(records);
    }

    public long totalPages() {
        return pageSize == 0 ? 0 : (total + pageSize - 1) / pageSize;
    }
}
