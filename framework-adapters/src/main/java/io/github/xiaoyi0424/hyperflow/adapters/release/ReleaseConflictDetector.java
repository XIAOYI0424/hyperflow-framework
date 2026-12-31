package io.github.xiaoyi0424.hyperflow.adapters.release;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 13 · 并发发布冲突检测：同一模块在并发发布中出现多个版本、
 * 变更模块范围重叠或依赖冲突时提前拦截，避免发布互相覆盖。
 */
public final class ReleaseConflictDetector {
    public record Release(String releaseId, Map<String, String> moduleVersions) {
        public Release {
            moduleVersions = moduleVersions == null ? Map.of() : Map.copyOf(moduleVersions);
        }
    }

    public List<String> detect(List<Release> releases) {
        List<String> conflicts = new ArrayList<>();
        for (int i = 0; i < releases.size(); i++) {
            for (int j = i + 1; j < releases.size(); j++) {
                Release a = releases.get(i);
                Release b = releases.get(j);
                for (Map.Entry<String, String> e : a.moduleVersions().entrySet()) {
                    String otherVersion = b.moduleVersions().get(e.getKey());
                    if (otherVersion == null) {
                        continue;
                    }
                    if (!otherVersion.equals(e.getValue())) {
                        conflicts.add("VERSION_CONFLICT:" + e.getKey() + " (" + e.getValue() + " vs "
                                + otherVersion + ")");
                    }
                    conflicts.add("MODULE_OVERLAP:" + e.getKey() + " (" + a.releaseId() + " vs "
                            + b.releaseId() + ")");
                }
            }
        }
        return List.copyOf(conflicts);
    }

    public Map<String, Object> report(List<Release> releases) {
        List<String> conflicts = detect(releases);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("conflictCount", conflicts.size());
        out.put("conflicts", conflicts);
        out.put("hasConflict", !conflicts.isEmpty());
        return out;
    }
}
