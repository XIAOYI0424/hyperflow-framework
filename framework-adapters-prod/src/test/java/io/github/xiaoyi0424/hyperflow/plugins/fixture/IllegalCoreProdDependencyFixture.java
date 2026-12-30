package io.github.xiaoyi0424.hyperflow.plugins.fixture;

import io.github.xiaoyi0424.hyperflow.adapters.prod.ProductionAdapterCatalog;

/**
 * 故意违规的夹具类：位于核心 plugins 包下却依赖可选 prod 适配器实现。
 * 仅用于 ProdAdapterBoundaryTest 负向验证，位于 test-classes 不会被生产类扫描导入。
 */
public final class IllegalCoreProdDependencyFixture {
    public static int adapterCount() {
        return ProductionAdapterCatalog.descriptors().size();
    }
}
