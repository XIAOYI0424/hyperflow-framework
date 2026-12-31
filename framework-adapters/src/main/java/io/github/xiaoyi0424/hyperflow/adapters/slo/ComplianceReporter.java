package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 9 · 治理合规报告聚合：汇总发布门禁、燃烧率告警、配置漂移与演练证据，
 * 产出可归档的合规快照，形成「观测 → 决策 → 证据」闭环。
 */
public final class ComplianceReporter {
    public Map<String, Object> build(String version,
                                     CanaryReleaseController.Phase releasePhase,
                                     boolean releaseReady,
                                     List<String> burnAlerts,
                                     List<String> configDrifts,
                                     int drillCount) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("date", LocalDate.now().toString());
        report.put("version", version);
        report.put("releasePhase", releasePhase.name());
        report.put("releaseReady", releaseReady);
        report.put("burnAlerts", List.copyOf(burnAlerts));
        report.put("configDrifts", List.copyOf(configDrifts));
        report.put("drillCount", drillCount);
        boolean compliant = releaseReady && burnAlerts.isEmpty() && configDrifts.isEmpty();
        report.put("compliant", compliant);
        return report;
    }
}
