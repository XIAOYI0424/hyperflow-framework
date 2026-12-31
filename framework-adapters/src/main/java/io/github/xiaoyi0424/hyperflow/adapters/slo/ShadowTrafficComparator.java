package io.github.xiaoyi0424.hyperflow.adapters.slo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 阶段 10 · 影子流量对比：灰度前把同一输入同时喂给稳定版与新版本，
 * 比对输出一致性；差异率超过阈值即判定不等价，拒绝放量。
 */
public final class ShadowTrafficComparator {
    private int total;
    private int diffs;

    public Map<String, Object> compare(Object stableOutput, Object candidateOutput) {
        total++;
        boolean equal = Objects.equals(stableOutput, candidateOutput);
        if (!equal) {
            diffs++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("equal", equal);
        result.put("diffRate", diffRate());
        result.put("total", total);
        return result;
    }

    public double diffRate() {
        return total == 0 ? 0.0 : (double) diffs / total;
    }

    public List<String> verdicts() {
        List<String> out = new ArrayList<>();
        out.add(diffs == 0 ? "IDENTICAL" : "DIVERGED:" + diffs + "/" + total);
        return List.copyOf(out);
    }

    /** 差异率是否在允许范围内（用于灰度前等价性门禁）。 */
    public boolean equivalentWithin(double maxDiffRate) {
        return total > 0 && diffRate() <= maxDiffRate;
    }
}
