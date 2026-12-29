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
                .importPackages(ROOT);
    }

    @Test
    void domainMustHaveZeroThirdPartyDependency() {
        ArchRule rule = noClasses()
                .that().resideInAPackage(ROOT + ".domain..")
                .should().dependOnClassesThat()
                .resideOutsideOfPackages("java..", ROOT + ".domain..")
                .because("纯业务内核必须零框架/中间件依赖");
        rule.check(productionClasses());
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
                .optionalLayer("Metadata").definedBy(ROOT + ".metadata..")
                .layer("Action").definedBy(ROOT + ".action..")
                .optionalLayer("Adapters").definedBy(ROOT + ".adapters..")
                .optionalLayer("Plugins").definedBy(ROOT + ".plugins..")
                .layer("Sample").definedBy(ROOT + ".sample..")
                .whereLayer("Domain").mayNotAccessAnyLayer()
                .whereLayer("SPI").mayOnlyAccessLayers("Domain")
                .whereLayer("Stability").mayOnlyAccessLayers("SPI", "Domain")
                .whereLayer("Metadata").mayOnlyAccessLayers("SPI", "Domain")
                .whereLayer("Action").mayOnlyAccessLayers("SPI", "Domain", "Stability", "Metadata")
                .whereLayer("Sample").mayOnlyAccessLayers("SPI", "Domain")
                .check(productionClasses());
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
        assertTrue(classes.stream().anyMatch(c -> c.getName().contains(".sample.")));
    }
}
