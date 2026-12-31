package io.github.xiaoyi0424.hyperflow.adapters.release;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 13 · 发布编排器：按多环境拓扑顺序晋级，每个环境需通过门禁；
 * 禁止越序晋级与跳过门禁，记录晋级/阻断/回滚事件。
 */
public final class ReleaseOrchestrator {
    public enum Outcome {
        PROMOTED, BLOCKED, ROLLED_BACK
    }

    public record Event(String environment, Outcome outcome, String detail) {
    }

    public interface Gate {
        boolean allow(String environment);
    }

    private final EnvironmentTopology topology;
    private final List<Event> events = new ArrayList<>();
    private String current;

    public ReleaseOrchestrator(EnvironmentTopology topology) {
        this.topology = topology;
    }

    /** 晋级到下一个环境；门禁不通过则不晋级并记录阻断。 */
    public Outcome promote(Gate gate) {
        String next = topology.promotionPath(current).stream().findFirst().orElse(null);
        if (next == null) {
            events.add(new Event(current, Outcome.BLOCKED, "already at terminal environment"));
            return Outcome.BLOCKED;
        }
        if (!gate.allow(next)) {
            events.add(new Event(next, Outcome.BLOCKED, "gate rejected"));
            return Outcome.BLOCKED;
        }
        current = next;
        events.add(new Event(next, Outcome.PROMOTED, "gate passed"));
        return Outcome.PROMOTED;
    }

    /** 回滚到上一个环境（或清空当前环境）；记录回滚事件。 */
    public Outcome rollback() {
        if (current == null) {
            events.add(new Event(null, Outcome.BLOCKED, "nothing to rollback"));
            return Outcome.BLOCKED;
        }
        String from = current;
        current = previousOf(current);
        events.add(new Event(from, Outcome.ROLLED_BACK, "rolled back to " + (current == null ? "none" : current)));
        return Outcome.ROLLED_BACK;
    }

    public String current() {
        return current;
    }

    public List<Event> events() {
        return List.copyOf(events);
    }

    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("current", current == null ? "NONE" : current);
        out.put("eventCount", events.size());
        out.put("promotions", events.stream().filter(e -> e.outcome() == Outcome.PROMOTED).count());
        out.put("blocked", events.stream().filter(e -> e.outcome() == Outcome.BLOCKED).count());
        out.put("rollbacks", events.stream().filter(e -> e.outcome() == Outcome.ROLLED_BACK).count());
        return out;
    }

    private String previousOf(String environment) {
        int idx = topology.indexOf(environment);
        return idx <= 0 ? null : topology.environments().get(idx - 1);
    }
}
