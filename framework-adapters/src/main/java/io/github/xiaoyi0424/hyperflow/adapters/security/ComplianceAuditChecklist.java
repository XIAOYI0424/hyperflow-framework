package io.github.xiaoyi0424.hyperflow.adapters.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 14 · 合规审计清单：把阶段 0~14 的治理红线沉淀为可自动判定的检查项，
 * 逐项给出通过/未通过与说明，产出可归档的合规报告。
 */
public final class ComplianceAuditChecklist {
    public record Item(String id, String title, boolean passed, String detail) {
    }

    public record Report(Instant generatedAt, List<Item> items) {
        public Report {
            items = List.copyOf(items);
        }

        public boolean compliant() {
            return items.stream().allMatch(Item::passed);
        }
    }

    public Report evaluate(Map<String, Boolean> signals) {
        List<Item> items = new ArrayList<>();
        add(items, "LICENSE", "依赖许可证白名单", signals, "licenseOk");
        add(items, "ARCH_REDLINE", "ArchUnit 解耦红线", signals, "archOk");
        add(items, "AUDIT", "审计留痕", signals, "auditOk");
        add(items, "MASKING", "敏感数据脱敏", signals, "maskingOk");
        add(items, "PLUGIN_SIGNATURE", "插件签名校验", signals, "signatureOk");
        add(items, "CHAOS_DRILL", "故障注入演练", signals, "drillOk");
        add(items, "ERROR_BUDGET", "错误预算门禁", signals, "budgetOk");
        return new Report(Instant.now(), items);
    }

    private static void add(List<Item> items, String id, String title,
                            Map<String, Boolean> signals, String key) {
        boolean passed = Boolean.TRUE.equals(signals.get(key));
        items.add(new Item(id, title, passed, passed ? "OK" : "MISSING_OR_FAILED:" + key));
    }

    public Map<String, Object> toMap(Report report) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", report.generatedAt().toString());
        out.put("compliant", report.compliant());
        out.put("passed", report.items().stream().filter(Item::passed).count());
        out.put("total", report.items().size());
        out.put("failedItems", report.items().stream().filter(i -> !i.passed()).map(Item::id).toList());
        return out;
    }
}
