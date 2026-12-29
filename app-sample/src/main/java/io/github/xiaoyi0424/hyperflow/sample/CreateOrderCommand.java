package io.github.xiaoyi0424.hyperflow.sample;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;

import java.math.BigDecimal;

/**
 * 示例业务命令：创建订单。纯领域对象，不携带任何框架注解。
 */
public record CreateOrderCommand(String sku, int quantity, BigDecimal amount, String requestId)
        implements Command {
}
