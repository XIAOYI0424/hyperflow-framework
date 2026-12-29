package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;

/**
 * 基于 BizContext 属性的数据权限提供者（MVP 实现）。
 * 从 attributes 读取 hf.dataPerm（self/tenant/all）与 hf.columnPerm，
 * 由框架运行时统一注入，业务代码不感知。
 */
public final class AttributePermissionProvider implements PermissionProvider {
    public static final String DATA_PERM_KEY = "hf.dataPerm";
    public static final String COLUMN_PERM_KEY = "hf.columnPerm";

    @Override
    public String name() {
        return "attribute-permission";
    }

    @Override
    public String dataPermissionExpression(String modelName, BizContext context) {
        String key = modelName.endsWith(".columns") ? COLUMN_PERM_KEY : DATA_PERM_KEY;
        return context.attributes().getOrDefault(key, "tenant");
    }
}
