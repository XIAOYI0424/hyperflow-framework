package io.github.xiaoyi0424.hyperflow.adapters.architecture;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Stage12ArchitectureKnowledgeTest {

    @Test
    void ruleInspectorPassesLegalGraphAndFlagsIllegalDependency() {
        ArchitectureRuleInspector inspector = new ArchitectureRuleInspector();
        List<ArchitectureRuleInspector.Dependency> legal = List.of(
                new ArchitectureRuleInspector.Dependency("spi", "domain"),
                new ArchitectureRuleInspector.Dependency("action", "metadata"),
                new ArchitectureRuleInspector.Dependency("sample", "spi"),
                new ArchitectureRuleInspector.Dependency("plugins", "spi"));
        assertTrue(inspector.inspect(legal).isEmpty());
        assertEquals(true, inspector.report(legal).get("passed"));

        List<ArchitectureRuleInspector.Dependency> illegal = List.of(
                new ArchitectureRuleInspector.Dependency("domain", "adapters"),
                new ArchitectureRuleInspector.Dependency("spi", "stability"),
                new ArchitectureRuleInspector.Dependency("plugins", "action"));
        List<ArchitectureRuleInspector.Violation> violations = inspector.inspect(illegal);
        assertEquals(3, violations.size());
        assertTrue(violations.stream().allMatch(v -> v.rule().equals("ILLEGAL_DEPENDENCY")));
        assertEquals(false, inspector.report(illegal).get("passed"));
    }

    @Test
    void ruleInspectorDetectsCycle() {
        ArchitectureRuleInspector inspector = new ArchitectureRuleInspector();
        List<ArchitectureRuleInspector.Violation> v = inspector.inspect(List.of(
                new ArchitectureRuleInspector.Dependency("spi", "domain"),
                new ArchitectureRuleInspector.Dependency("domain", "spi")));
        assertTrue(v.stream().anyMatch(x -> x.rule().equals("CYCLE")));
    }

    @Test
    void dependencyGraphComputesImpactAndCycle() {
        DependencyGraph graph = new DependencyGraph()
                .addEdge("action", "metadata")
                .addEdge("action", "stability")
                .addEdge("metadata", "spi")
                .addEdge("stability", "spi")
                .addEdge("spi", "domain");
        assertEquals(Set.of("metadata", "stability", "spi", "domain"),
                graph.transitiveDependencies("action"));
        assertEquals(Set.of("metadata", "stability", "action"),
                graph.impactedBy("spi"), "spi 变更影响所有上游");
        assertFalse(graph.hasCycle());
        assertTrue(new DependencyGraph().addEdge("a", "b").addEdge("b", "a").hasCycle());
    }

    @Test
    void apiCompatibilityBlocksBreakingChanges() {
        ApiCompatibilityChecker checker = new ApiCompatibilityChecker();
        ApiCompatibilityChecker.ApiSurface baseline = new ApiCompatibilityChecker.ApiSurface(
                "spi.plugin", 1, Map.of("Plugin.start", "void start()", "Plugin.stop", "void stop()"));
        ApiCompatibilityChecker.ApiSurface additive = new ApiCompatibilityChecker.ApiSurface(
                "spi.plugin", 1, Map.of("Plugin.start", "void start()", "Plugin.stop", "void stop()",
                "Plugin.health", "boolean health()"));
        ApiCompatibilityChecker.CompatibilityResult ok = checker.check(baseline, additive);
        assertTrue(ok.compatible());
        assertEquals(List.of("ADDED:Plugin.health"), ok.additions());

        ApiCompatibilityChecker.ApiSurface breaking = new ApiCompatibilityChecker.ApiSurface(
                "spi.plugin", 1, Map.of("Plugin.start", "void start(String[])"));
        ApiCompatibilityChecker.CompatibilityResult bad = checker.check(baseline, breaking);
        assertFalse(bad.compatible());
        assertTrue(bad.breakingChanges().contains("REMOVED:Plugin.stop"));
        assertTrue(bad.breakingChanges().stream().anyMatch(s -> s.startsWith("SIGNATURE_CHANGED:Plugin.start")));

        ApiCompatibilityChecker.ApiSurface majorBump = new ApiCompatibilityChecker.ApiSurface(
                "spi.plugin", 2, baseline.signatures());
        assertFalse(checker.check(baseline, majorBump).compatible(), "主版本变化判为破坏性");
    }

    @Test
    void adrRegistryLifecycleAndSearch() {
        AdrRegistry registry = new AdrRegistry();
        AdrRegistry.Adr adr1 = registry.propose("解耦铁律", "Domain 零依赖", "所有模块单向依赖内核");
        AdrRegistry.Adr adr2 = registry.propose("Outbox 方案", "本地事务写发件箱", "保证至少一次投递");
        assertTrue(registry.transition(adr1.id(), AdrRegistry.Status.ACCEPTED));
        assertTrue(registry.transition(adr1.id(), AdrRegistry.Status.SUPERSEDED));
        assertFalse(registry.transition(adr1.id(), AdrRegistry.Status.ACCEPTED), "终态不可再流转");
        assertTrue(registry.transition(adr2.id(), AdrRegistry.Status.ACCEPTED));
        assertEquals(1, registry.search("outbox").size());
        assertEquals(2, registry.all().size());
        assertNull(registry.get(999));
    }

    @Test
    void knowledgeBaseSearchByKeywordAndTags() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.add("k1", "Redis 宕机", "缓存连接超时", "降级直连 DB 并收紧限流", "观察 P99 与数据库负载",
                Set.of("redis", "降级"));
        kb.add("k2", "MQ 不可用", "消息发送失败", "Outbox 累积待投，恢复后补投", "Outbox 清零",
                Set.of("mq", "降级"));
        assertEquals(1, kb.search("Redis", Set.of()).size());
        assertEquals(2, kb.search("", Set.of("降级")).size());
        assertEquals(1, kb.search("补投", Set.of("mq")).size());
        assertEquals(0, kb.search("Redis", Set.of("mq")).size());
        assertEquals(Set.of("redis", "mq", "降级"), kb.tags());
        assertEquals(2, kb.size());
        assertNotNull(kb.get("k1"));
    }
}
