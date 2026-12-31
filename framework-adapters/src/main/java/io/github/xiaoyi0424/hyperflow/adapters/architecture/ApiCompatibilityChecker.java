package io.github.xiaoyi0424.hyperflow.adapters.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 12 · API 兼容性检查：比对旧版（基线）与新版契约签名集合，
 * 新增兼容、删除/改名/签名变更判为破坏性变更，须升主版本或提供兼容层。
 */
public final class ApiCompatibilityChecker {
    public record ApiSurface(String spiName, int majorVersion, Map<String, String> signatures) {
        public ApiSurface {
            signatures = signatures == null ? Map.of() : Map.copyOf(signatures);
        }
    }

    public record CompatibilityResult(boolean compatible, List<String> breakingChanges, List<String> additions) {
    }

    public CompatibilityResult check(ApiSurface baseline, ApiSurface candidate) {
        List<String> breaking = new ArrayList<>();
        List<String> additions = new ArrayList<>();
        if (baseline.majorVersion() != candidate.majorVersion()) {
            breaking.add("MAJOR_VERSION_CHANGED:" + baseline.majorVersion() + "->" + candidate.majorVersion());
        }
        for (Map.Entry<String, String> e : baseline.signatures().entrySet()) {
            String newSig = candidate.signatures().get(e.getKey());
            if (newSig == null) {
                breaking.add("REMOVED:" + e.getKey());
            } else if (!newSig.equals(e.getValue())) {
                breaking.add("SIGNATURE_CHANGED:" + e.getKey() + " (" + e.getValue() + " -> " + newSig + ")");
            }
        }
        for (String key : candidate.signatures().keySet()) {
            if (!baseline.signatures().containsKey(key)) {
                additions.add("ADDED:" + key);
            }
        }
        return new CompatibilityResult(breaking.isEmpty(), List.copyOf(breaking), List.copyOf(additions));
    }

    public Map<String, Object> report(ApiSurface baseline, ApiSurface candidate) {
        CompatibilityResult r = check(baseline, candidate);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("spi", candidate.spiName());
        out.put("compatible", r.compatible());
        out.put("breakingChanges", r.breakingChanges());
        out.put("additions", r.additions());
        return out;
    }
}
