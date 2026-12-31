package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 9 · 发布前准入检查：聚合错误预算、演练证据与配置签名等门禁，
 * 任一不过即拒绝发布，产出可归档的准入报告。
 */
public final class ReleaseReadinessCheck {
    public record CheckItem(String name, boolean passed, String detail) {
    }

    public List<CheckItem> evaluate(Map<String, Object> metrics,
                                    boolean chaosDrillsPassed,
                                    boolean signaturesValid) {
        List<CheckItem> items = new ArrayList<>();
        long traffic = ((Number) metrics.getOrDefault("traffic", 0)).longValue();
        long errors = ((Number) metrics.getOrDefault("errors", 0)).longValue();
        long p99 = ((Number) metrics.getOrDefault("p99Ms", 0)).longValue();

        items.add(new CheckItem("ERROR_BUDGET", traffic == 0 || errors / (double) traffic <= 0.0001,
                "errors=" + errors + "/traffic=" + traffic));
        items.add(new CheckItem("P99_SLO", p99 <= 200, "p99Ms=" + p99));
        items.add(new CheckItem("CHAOS_DRILLS", chaosDrillsPassed, "7-fault suite"));
        items.add(new CheckItem("PLUGIN_SIGNATURES", signaturesValid, "SHA-256 verification"));
        return List.copyOf(items);
    }

    public boolean ready(List<CheckItem> items) {
        return items.stream().allMatch(CheckItem::passed);
    }
}
