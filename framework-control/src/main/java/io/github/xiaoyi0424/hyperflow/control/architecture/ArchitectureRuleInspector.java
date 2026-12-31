package io.github.xiaoyi0424.hyperflow.control.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 12 · 架构规则巡检：以模块依赖声明为输入，按阶段 0 起的解耦铁律输出违规清单，
 * 结果可审计、可作为 CI 门禁证据（只产出结果，不改业务代码）。
 */
public final class ArchitectureRuleInspector {
    public record Dependency(String from, String to) {
    }

    public record Violation(String rule, String detail) {
    }

    private static final Map<String, List<String>> ALLOWED_LAYERS = Map.of(
            "domain", List.of(),
            "spi", List.of("domain"),
            "stability", List.of("spi", "domain"),
            "metadata", List.of("spi", "domain"),
            "control", List.of("spi", "domain"),
            "action", List.of("spi", "domain", "stability", "metadata"),
            "adapters", List.of("spi", "domain", "stability", "metadata", "action", "control"),
            "plugins", List.of("spi", "domain", "metadata"),
            "sample", List.of("spi", "domain"));

    /** 巡检：返回违规列表，空列表表示全部通过。 */
    public List<Violation> inspect(List<Dependency> dependencies) {
        List<Violation> violations = new ArrayList<>();
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (Dependency d : dependencies) {
            graph.computeIfAbsent(d.from(), k -> new ArrayList<>()).add(d.to());
            List<String> allowed = ALLOWED_LAYERS.get(layerOf(d.from()));
            if (allowed == null) {
                violations.add(new Violation("UNKNOWN_LAYER", d.from() + " -> " + d.to()));
            } else if (!allowed.contains(layerOf(d.to())) && !d.from().equals(d.to())) {
                violations.add(new Violation("ILLEGAL_DEPENDENCY", d.from() + " -> " + d.to()));
            }
        }
        if (hasCycle(graph)) {
            violations.add(new Violation("CYCLE", "module dependency cycle detected"));
        }
        return List.copyOf(violations);
    }

    public Map<String, Object> report(List<Dependency> dependencies) {
        List<Violation> violations = inspect(dependencies);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("passed", violations.isEmpty());
        out.put("violationCount", violations.size());
        out.put("violations", violations.stream().map(v -> v.rule() + ":" + v.detail()).toList());
        return out;
    }

    private static String layerOf(String moduleName) {
        String name = moduleName.toLowerCase();
        for (String layer : ALLOWED_LAYERS.keySet()) {
            if (name.contains(layer)) {
                return layer;
            }
        }
        return "unknown";
    }

    private static boolean hasCycle(Map<String, List<String>> graph) {
        Map<String, Integer> state = new LinkedHashMap<>();
        for (String node : graph.keySet()) {
            if (state.getOrDefault(node, 0) == 0 && dfs(node, graph, state)) {
                return true;
            }
        }
        return false;
    }

    private static boolean dfs(String node, Map<String, List<String>> graph, Map<String, Integer> state) {
        state.put(node, 1);
        for (String next : graph.getOrDefault(node, List.of())) {
            int s = state.getOrDefault(next, 0);
            if (s == 1) {
                return true;
            }
            if (s == 0 && dfs(next, graph, state)) {
                return true;
            }
        }
        state.put(node, 2);
        return false;
    }
}
