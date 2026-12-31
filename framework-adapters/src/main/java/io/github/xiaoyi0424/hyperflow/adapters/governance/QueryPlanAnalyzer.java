package io.github.xiaoyi0424.hyperflow.adapters.governance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 11 · 查询计划审查：分析扫描方式、过滤列是否走索引与预估扫描行数，
 * 识别全表扫描/索引缺失/高代价查询并给出优化建议，防慢查询拖垮核心链路。
 */
public final class QueryPlanAnalyzer {
    public enum ScanType {
        PRIMARY_KEY_LOOKUP, INDEX_SCAN, FULL_SCAN
    }

    public record QueryPlan(String query, ScanType scanType, boolean filterIndexed,
                            long estimatedRows, long cost) {
    }

    public record Analysis(QueryPlan plan, List<String> warnings, boolean acceptable) {
    }

    public Analysis analyze(QueryPlan plan) {
        List<String> warnings = new ArrayList<>();
        if (plan.scanType() == ScanType.FULL_SCAN) {
            warnings.add("FULL_TABLE_SCAN");
        }
        if (!plan.filterIndexed() && plan.scanType() != ScanType.PRIMARY_KEY_LOOKUP) {
            warnings.add("FILTER_COLUMN_NOT_INDEXED");
        }
        if (plan.estimatedRows() > 10_000) {
            warnings.add("HIGH_ROW_COUNT");
        }
        if (plan.cost() > 5000) {
            warnings.add("HIGH_COST");
        }
        boolean acceptable = !warnings.contains("FULL_TABLE_SCAN") && plan.cost() <= 5000;
        return new Analysis(plan, List.copyOf(warnings), acceptable);
    }

    public Map<String, Object> explain(QueryPlan plan) {
        Analysis a = analyze(plan);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", plan.query());
        out.put("scanType", plan.scanType().name());
        out.put("acceptable", a.acceptable());
        out.put("warnings", a.warnings());
        out.put("suggestion", a.acceptable() ? "OK"
                : a.warnings().contains("FILTER_COLUMN_NOT_INDEXED") ? "ADD_INDEX"
                : "REWRITE_QUERY");
        return out;
    }
}
