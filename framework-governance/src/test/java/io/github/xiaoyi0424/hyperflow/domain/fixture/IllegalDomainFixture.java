package io.github.xiaoyi0424.hyperflow.domain.fixture;

import org.junit.jupiter.api.Assertions;

/**
 * 故意违规的夹具类：位于 domain 包下却依赖第三方库（JUnit）。
 * 仅用于 ArchitectureTest.domainRuleRejectsIllegalThirdPartyDependency 负向验证，
 * 位于 test-classes 故不会被生产类扫描导入。
 */
public final class IllegalDomainFixture {
    public static void illegal() {
        Assertions.assertTrue(true);
    }
}
