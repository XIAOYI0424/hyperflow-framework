package io.github.xiaoyi0424.hyperflow.control.slo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 9 · 配置漂移检测：以审批通过的基线快照为准，比对运行中配置，
 * 检出未授权新增/修改/缺失的键，防止绕过 PushConfigCenter 的暗改。
 */
public final class ConfigDriftDetector {
    private Map<String, String> baseline = Map.of();

    public void adoptBaseline(Map<String, String> approvedConfig) {
        this.baseline = approvedConfig == null ? Map.of() : Map.copyOf(approvedConfig);
    }

    public List<String> detect(Map<String, String> runtimeConfig) {
        List<String> drifts = new ArrayList<>();
        Map<String, String> runtime = runtimeConfig == null ? Map.of() : runtimeConfig;
        for (Map.Entry<String, String> e : baseline.entrySet()) {
            String actual = runtime.get(e.getKey());
            if (actual == null) {
                drifts.add("MISSING:" + e.getKey());
            } else if (!actual.equals(e.getValue())) {
                drifts.add("MODIFIED:" + e.getKey());
            }
        }
        for (String key : runtime.keySet()) {
            if (!baseline.containsKey(key)) {
                drifts.add("UNAPPROVED:" + key);
            }
        }
        return List.copyOf(drifts);
    }
}
