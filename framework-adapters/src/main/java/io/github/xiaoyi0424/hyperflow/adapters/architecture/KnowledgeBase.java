package io.github.xiaoyi0424.hyperflow.adapters.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 12 · 运维知识库：沉淀「故障现象 → 处置步骤 → 验证方法」条目，
 * 按标签与关键字检索，支撑值班与应急演练（与 Runbook 配套）。
 */
public final class KnowledgeBase {
    public record Entry(String id, String title, String symptom, String remedy, String verification,
                        Set<String> tags) {
        public Entry {
            tags = tags == null ? Set.of() : Set.copyOf(tags);
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public void add(String id, String title, String symptom, String remedy, String verification,
                    Set<String> tags) {
        entries.put(id, new Entry(id, title, symptom, remedy, verification, tags));
    }

    public Entry get(String id) {
        return entries.get(id);
    }

    /** 按关键字检索（标题/现象/处置/验证），结果按标签过滤（为空表示不过滤）。 */
    public List<Entry> search(String keyword, Set<String> requiredTags) {
        String k = keyword == null ? "" : keyword.toLowerCase();
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            boolean keywordHit = e.title().toLowerCase().contains(k)
                    || e.symptom().toLowerCase().contains(k)
                    || e.remedy().toLowerCase().contains(k)
                    || e.verification().toLowerCase().contains(k);
            boolean tagHit = requiredTags == null || requiredTags.isEmpty()
                    || e.tags().containsAll(requiredTags);
            if (keywordHit && tagHit) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    public Set<String> tags() {
        Set<String> all = new LinkedHashSet<>();
        for (Entry e : entries.values()) {
            all.addAll(e.tags());
        }
        return all;
    }

    public int size() {
        return entries.size();
    }
}
