package io.github.xiaoyi0424.hyperflow.adapters.release;

import io.github.xiaoyi0424.hyperflow.adapters.architecture.DependencyGraph;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 13 · 变更影响传播：结合依赖图把一组变更模块传播为受影响模块闭包，
 * 并按模块约定映射到回归测试集，供发布前准入与回归编排使用。
 */
public final class ChangeImpactPropagator {
    private final DependencyGraph graph;
    private final Map<String, List<String>> moduleTests = new LinkedHashMap<>();

    public ChangeImpactPropagator(DependencyGraph graph) {
        this.graph = graph;
    }

    public void registerTests(String module, List<String> tests) {
        moduleTests.put(module, List.copyOf(tests));
    }

    public record Impact(Set<String> impactedModules, Set<String> regressionTests) {
    }

    public Impact propagate(Set<String> changedModules) {
        Set<String> modules = new LinkedHashSet<>();
        for (String changed : changedModules) {
            modules.add(changed);
            modules.addAll(graph.impactedBy(changed));
        }
        Set<String> tests = new LinkedHashSet<>();
        for (String module : modules) {
            tests.addAll(moduleTests.getOrDefault(module, List.of()));
        }
        return new Impact(Set.copyOf(modules), Set.copyOf(tests));
    }

    public Map<String, Object> report(Set<String> changedModules) {
        Impact impact = propagate(changedModules);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("changed", changedModules);
        out.put("impactedModules", impact.impactedModules());
        out.put("regressionTests", impact.regressionTests());
        out.put("impactCount", impact.impactedModules().size());
        return out;
    }
}
