package io.github.xiaoyi0424.hyperflow.adapters.prod;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 阶段 7 负向验证：核心模块依赖可选 prod 适配器必须被 ArchUnit 拦截。 */
class ProdAdapterBoundaryTest {

    private static final String ROOT = "io.github.xiaoyi0424.hyperflow";

    static ArchRule coreMustNotDependOnProdAdaptersRule() {
        return noClasses()
                .that().resideInAnyPackage(
                        ROOT + ".domain..", ROOT + ".spi..", ROOT + ".stability..",
                        ROOT + ".metadata..", ROOT + ".action..", ROOT + ".adapters..",
                        ROOT + ".plugins..", ROOT + ".sample..")
                .and().resideOutsideOfPackages(ROOT + ".adapters.prod..")
                .should().dependOnClassesThat()
                .resideInAPackage(ROOT + ".adapters.prod..")
                .because("核心模块不得依赖可选生产适配器，保证默认构建零第三方依赖");
    }

    @Test
    void coreMustNotDependOnProdAdapters() {
        coreMustNotDependOnProdAdaptersRule().check(new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ROOT));
    }

    @Test
    void ruleRejectsIllegalCoreDependency() {
        assertThrows(AssertionError.class, () -> coreMustNotDependOnProdAdaptersRule()
                .check(new ClassFileImporter().importClasses(
                        io.github.xiaoyi0424.hyperflow.plugins.fixture.IllegalCoreProdDependencyFixture.class)),
                "核心模块依赖 prod 适配器时应被 ArchUnit 拦截");
    }
}
