package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 查询语义单源工具（补齐阶段 AN）：排序与分页的共享实现，
 * 引擎、存储下推候选集与业务网关共用同一语义，消除"两张皮"。
 *
 * <p>分页必须在权限过滤之后调用（治理不搬家）：本工具只做排序与切片，
 * 不做任何权限判断；调用方负责先完成租户/行级权限过滤。
 */
public final class RecordQueries {

    private RecordQueries() {
    }

    /**
     * 按查询条件排序并分页切片（单源语义）。
     * {@code total} 应在排序前由调用方取 {@code records.size()}。
     */
    public static List<Map<String, Object>> sortAndPage(List<Map<String, Object>> records,
                                                        RecordQuery query) {
        List<Map<String, Object>> sorted = new ArrayList<>(records);
        if (!query.orders().isEmpty()) {
            sorted.sort(query.sortComparator());
        }
        if (!query.paged()) {
            return List.copyOf(sorted);
        }
        int from = Math.min((query.pageNo() - 1) * query.pageSize(), sorted.size());
        int to = Math.min(from + query.pageSize(), sorted.size());
        return List.copyOf(sorted.subList(from, to));
    }
}
