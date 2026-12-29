package io.github.xiaoyi0424.hyperflow.spi.permission;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

/**
 * 数据权限提供者 SPI。
 * 由运行时统一注入权限条件，业务侧禁止手写权限 SQL，避免漏查/重复查。
 */
public interface PermissionProvider {
    String name();

    /** 返回作用于指定模型的数据权限表达式，供运行时拼接 */
    String dataPermissionExpression(String modelName, BizContext context);
}
