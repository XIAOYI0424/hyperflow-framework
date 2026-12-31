package io.github.xiaoyi0424.hyperflow.adapters.release;

import java.util.ArrayList;
import java.util.List;

/**
 * 阶段 13 · 多环境拓扑：定义发布链路（如 DEV → STAGING → CANARY → PROD）
 * 与晋级顺序校验，禁止跨级越序晋级。
 */
public final class EnvironmentTopology {
    private final List<String> environments;

    public EnvironmentTopology(List<String> environments) {
        if (environments == null || environments.isEmpty()) {
            throw new IllegalArgumentException("topology requires at least one environment");
        }
        this.environments = List.copyOf(environments);
    }

    public List<String> environments() {
        return environments;
    }

    public int indexOf(String environment) {
        int idx = environments.indexOf(environment);
        if (idx < 0) {
            throw new IllegalArgumentException("Unknown environment: " + environment);
        }
        return idx;
    }

    /** 合法晋级路径：目标必须是当前环境的下一级，或从首个环境起步。 */
    public boolean canPromote(String from, String to) {
        int toIdx = indexOf(to);
        if (from == null) {
            return toIdx == 0;
        }
        int fromIdx = indexOf(from);
        return toIdx == fromIdx + 1;
    }

    public List<String> promotionPath(String from) {
        List<String> path = new ArrayList<>();
        int start = from == null ? 0 : indexOf(from) + 1;
        for (int i = start; i < environments.size(); i++) {
            path.add(environments.get(i));
        }
        return List.copyOf(path);
    }
}
