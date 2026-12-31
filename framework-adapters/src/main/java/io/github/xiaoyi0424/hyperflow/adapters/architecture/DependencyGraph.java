package io.github.xiaoyi0424.hyperflow.adapters.architecture;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 12 · 依赖图与变更影响分析：构建有向依赖图、查询传递依赖闭包，
 * 评估某节点变更影响面（哪些下游/上游会受影响），并检测循环依赖。
 */
public final class DependencyGraph {
    private final Map<String, Set<String>> edges = new LinkedHashMap<>();

    public DependencyGraph addEdge(String from, String to) {
        edges.computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to);
        edges.computeIfAbsent(to, k -> new LinkedHashSet<>());
        return this;
    }

    /** 从起点出发的传递依赖闭包（不含起点自身）。 */
    public Set<String> transitiveDependencies(String start) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String node = queue.poll();
            for (String next : edges.getOrDefault(node, Set.of())) {
                if (visited.add(next)) {
                    queue.add(next);
                }
            }
        }
        visited.remove(start);
        return visited;
    }

    /** 变更影响面：直接/间接依赖该节点的所有模块（反向闭包）。 */
    public Set<String> impactedBy(String changedNode) {
        Set<String> impacted = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(changedNode);
        while (!queue.isEmpty()) {
            String node = queue.poll();
            for (Map.Entry<String, Set<String>> e : edges.entrySet()) {
                if (e.getValue().contains(node) && !e.getKey().equals(changedNode)
                        && impacted.add(e.getKey())) {
                    queue.add(e.getKey());
                }
            }
        }
        return impacted;
    }

    public boolean hasCycle() {
        Map<String, Integer> state = new LinkedHashMap<>();
        for (String node : edges.keySet()) {
            if (state.getOrDefault(node, 0) == 0 && dfs(node, state)) {
                return true;
            }
        }
        return false;
    }

    public List<String> nodes() {
        return List.copyOf(edges.keySet());
    }

    private boolean dfs(String node, Map<String, Integer> state) {
        state.put(node, 1);
        for (String next : edges.getOrDefault(node, Set.of())) {
            int s = state.getOrDefault(next, 0);
            if (s == 1) {
                return true;
            }
            if (s == 0 && dfs(next, state)) {
                return true;
            }
        }
        state.put(node, 2);
        return false;
    }
}
