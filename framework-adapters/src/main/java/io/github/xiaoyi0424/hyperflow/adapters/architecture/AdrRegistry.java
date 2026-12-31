package io.github.xiaoyi0424.hyperflow.adapters.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 12 · 架构决策记录（ADR）知识库：登记决策、状态流转
 * （PROPOSED → ACCEPTED → SUPERSEDED / REJECTED）与按关键字检索。
 */
public final class AdrRegistry {
    public enum Status {
        PROPOSED, ACCEPTED, REJECTED, SUPERSEDED
    }

    public record Adr(int id, String title, String decision, String impact, Status status) {
    }

    private final Map<Integer, Adr> records = new LinkedHashMap<>();
    private int sequence = 0;

    public Adr propose(String title, String decision, String impact) {
        Adr adr = new Adr(++sequence, title, decision, impact, Status.PROPOSED);
        records.put(adr.id(), adr);
        return adr;
    }

    public boolean transition(int id, Status target) {
        Adr current = records.get(id);
        if (current == null) {
            return false;
        }
        if (current.status() == Status.SUPERSEDED || current.status() == Status.REJECTED) {
            return false;
        }
        records.put(id, new Adr(current.id(), current.title(), current.decision(), current.impact(), target));
        return true;
    }

    public Adr get(int id) {
        return records.get(id);
    }

    /** 按关键字检索标题/决策/影响。 */
    public List<Adr> search(String keyword) {
        String k = keyword == null ? "" : keyword.toLowerCase();
        List<Adr> out = new ArrayList<>();
        for (Adr adr : records.values()) {
            if (adr.title().toLowerCase().contains(k)
                    || adr.decision().toLowerCase().contains(k)
                    || adr.impact().toLowerCase().contains(k)) {
                out.add(adr);
            }
        }
        return List.copyOf(out);
    }

    public List<Adr> all() {
        return List.copyOf(records.values());
    }
}
