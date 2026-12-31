package io.github.xiaoyi0424.hyperflow.governance;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 架构治理：在 CI 中强制解耦与稳定性规约（阶段 0 红线）。
 * 违反任意一条即构建失败，确保「解耦」不靠自觉而靠机器强制。
 */
class ArchitectureTest {

    private static final String ROOT = "io.github.xiaoyi0424.hyperflow";

    private static JavaClasses productionClasses() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(location -> !location.asURI().toString().contains("test-classes"))
                .importPackages(ROOT);
    }

    static ArchRule domainMustHaveZeroThirdPartyDependencyRule() {
        return noClasses()
                .that().resideInAPackage(ROOT + ".domain..")
                .should().dependOnClassesThat()
                .resideOutsideOfPackages("java..", ROOT + ".domain..")
                .because("纯业务内核必须零框架/中间件依赖");
    }

    @Test
    void domainMustHaveZeroThirdPartyDependency() {
        domainMustHaveZeroThirdPartyDependencyRule().check(productionClasses());
    }

    /** 负向验证：证明红线确实能拦截「domain 依赖第三方」的违规，防止规则形同虚设。 */
    @Test
    void domainRuleRejectsIllegalThirdPartyDependency() {
        JavaClasses illegal = new ClassFileImporter()
                .importClasses(io.github.xiaoyi0424.hyperflow.domain.fixture.IllegalDomainFixture.class);
        assertThrows(AssertionError.class,
                () -> domainMustHaveZeroThirdPartyDependencyRule().check(illegal),
                "domain 依赖第三方时应被 ArchUnit 拦截");
    }

    @Test
    void sampleAppMustOnlyDependOnDomainAndSpi() {
        ArchRule rule = classes()
                .that().resideInAPackage(ROOT + ".sample..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(
                        "java..",
                        ROOT + ".sample..",
                        ROOT + ".domain..",
                        ROOT + ".spi..")
                .because("业务模块禁止依赖 adapters/stability/action 等具体实现");
        rule.check(productionClasses());
    }

    @Test
    void spiMustNotDependOnConcreteLayers() {
        ArchRule rule = noClasses()
                .that().resideInAPackage(ROOT + ".spi..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + ".stability..",
                        ROOT + ".control..",
                        ROOT + ".action..",
                        ROOT + ".metadata..",
                        ROOT + ".adapters..",
                        ROOT + ".plugins..",
                        ROOT + ".sample..")
                .because("SPI 只依赖 domain，依赖方向单向指向内核");
        rule.check(productionClasses());
    }

    @Test
    void layersRespectDependencyDirection() {
        layeredArchitecture()
                .consideringOnlyDependenciesInLayers()
                .layer("Domain").definedBy(ROOT + ".domain..")
                .layer("SPI").definedBy(ROOT + ".spi..")
                .layer("Stability").definedBy(ROOT + ".stability..")
                .layer("Metadata").definedBy(ROOT + ".metadata..")
                .layer("Control").definedBy(ROOT + ".control..")
                .layer("Action").definedBy(ROOT + ".action..")
                .layer("Adapters").definedBy(ROOT + ".adapters..")
                .layer("Plugins").definedBy(ROOT + ".plugins..")
                .layer("Sample").definedBy(ROOT + ".sample..")
                .whereLayer("Domain").mayNotAccessAnyLayer()
                .whereLayer("SPI").mayOnlyAccessLayers("Domain")
                .whereLayer("Stability").mayOnlyAccessLayers("SPI", "Domain")
                .whereLayer("Metadata").mayOnlyAccessLayers("SPI", "Domain")
                .whereLayer("Control").mayOnlyAccessLayers("SPI", "Domain")
                .whereLayer("Action").mayOnlyAccessLayers("SPI", "Domain", "Stability", "Metadata")
                .whereLayer("Adapters").mayOnlyAccessLayers("SPI", "Domain", "Stability", "Metadata", "Action", "Control")
                .whereLayer("Plugins").mayOnlyAccessLayers("SPI", "Domain", "Metadata")
                .whereLayer("Sample").mayOnlyAccessLayers("SPI", "Domain")
                .check(productionClasses());
    }

    /** 阶段 5 治理红线：AI/MCP 插件不得直连底座实现，必须经 McpGovernance SPI 进入同一管道。 */
    static ArchRule aiMcpPluginsMustNotBypassGovernanceRule() {
        return noClasses()
                .that().resideInAPackage(ROOT + ".plugins..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        ROOT + ".adapters..",
                        ROOT + ".stability..",
                        ROOT + ".control..",
                        ROOT + ".action..")
                .because("AI/MCP 插件禁止绕过 McpGovernance 直连稳定性/适配器/治理内核/动作实现");
    }

    @Test
    void aiMcpPluginsMustNotBypassGovernance() {
        aiMcpPluginsMustNotBypassGovernanceRule().check(productionClasses());
    }

    /** 负向验证：证明 AI/MCP 治理红线确实能拦截绕过 SPI 的插件实现。 */
    @Test
    void aiMcpRuleRejectsIllegalPluginDependency() {
        JavaClasses illegal = new ClassFileImporter()
                .importClasses(io.github.xiaoyi0424.hyperflow.plugins.fixture.IllegalPluginFixture.class);
        assertThrows(AssertionError.class,
                () -> aiMcpPluginsMustNotBypassGovernanceRule().check(illegal),
                "插件直连底座实现时应被 ArchUnit 拦截");
    }

    /** 阶段 6 治理红线：MCP 传输层不得绕过 McpServer 直接调用具体工具。 */
    static ArchRule mcpTransportMustNotBypassServerRule() {
        return noClasses()
                .that().resideInAPackage(ROOT + ".plugins.mcp.transport..")
                .should().dependOnClassesThat()
                .resideInAPackage(ROOT + ".plugins.mcp.tools..")
                .because("传输层必须经 McpServer 统一鉴权与治理分发，禁止直连工具");
    }

    @Test
    void mcpTransportMustNotBypassServer() {
        mcpTransportMustNotBypassServerRule().check(productionClasses());
    }

    /** 负向验证：证明传输层红线确实能拦截直接依赖工具的实现。 */
    @Test
    void mcpTransportRuleRejectsIllegalToolDependency() {
        JavaClasses illegal = new ClassFileImporter()
                .importClasses(io.github.xiaoyi0424.hyperflow.plugins.mcp.transport.fixture.IllegalTransportFixture.class);
        assertThrows(AssertionError.class,
                () -> mcpTransportMustNotBypassServerRule().check(illegal),
                "传输层直连工具时应被 ArchUnit 拦截");
    }

    /** 阶段 7 红线：核心模块不得依赖可选 prod 适配器，保证默认构建零第三方 compile 依赖。 */
    static ArchRule coreMustNotDependOnProdAdaptersRule() {
        return noClasses()
                .that().resideInAnyPackage(
                        ROOT + ".domain..", ROOT + ".spi..", ROOT + ".stability..",
                        ROOT + ".metadata..", ROOT + ".action..", ROOT + ".adapters..",
                        ROOT + ".plugins..", ROOT + ".sample..")
                .and().resideOutsideOfPackages(ROOT + ".adapters.prod..")
                .should().dependOnClassesThat()
                .resideInAPackage(ROOT + ".adapters.prod..")
                .because("核心模块禁止依赖可选生产适配器实现");
    }

    @Test
    void coreMustNotDependOnProdAdapters() {
        coreMustNotDependOnProdAdaptersRule().check(productionClasses());
    }

    /** 阶段 7 红线：prod 适配器只依赖契约层、已允许的底座内核与治理内核（control）。 */
    static ArchRule prodAdaptersMustStayWithinContractBoundaryRule() {
        return classes()
                .that().resideInAPackage(ROOT + ".adapters.prod..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "javax..", ROOT + ".domain..", ROOT + ".spi..",
                        ROOT + ".adapters..", ROOT + ".metadata..", ROOT + ".control..")
                .allowEmptyShould(true)
                .because("生产适配器不得反向依赖 plugins/sample 等层");
    }

    @Test
    void prodAdaptersMustStayWithinContractBoundary() {
        prodAdaptersMustStayWithinContractBoundaryRule().check(productionClasses());
    }

    @Test
    void modulesMustBeFreeOfPackageCycles() {
        slices()
                .matching(ROOT + ".(*)..")
                .should().beFreeOfCycles()
                .because("模块间禁止循环依赖")
                .check(productionClasses());
    }

    @Test
    void governanceScannedExpectedModules() {
        var classes = productionClasses();
        assertTrue(classes.size() > 0, "应扫描到生产类");
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".domain.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".spi.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".stability.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".action.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".metadata.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".adapters.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".sample.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".spi.mcp.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".spi.ai.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.mcp.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.ai.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".adapters.mcp.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.mcp.transport.")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.ai.LlmAiModelAdapter")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.manager.PluginRegistry")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.slo.ErrorBudgetGate")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".plugins.manager.PluginSignatureVerifier")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.slo.CanaryReleaseController")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".adapters.observability.TraceRecorder")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.governance.DataMaskingPolicy")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.architecture.ArchitectureRuleInspector")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.release.ReleaseOrchestrator")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.security.AccessDecisionEngine")));
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".control.finops.ResourceQuotaManager")));
    }
}
