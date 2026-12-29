package io.github.xiaoyi0424.hyperflow.spi;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

/**
 * 业务动作唯一入口 SPI。
 *
 * <p>业务开发者实现此接口，仅编写纯业务流程；所有的认证、权限、事务、幂等、
 * 限流、熔断、缓存、审计等横切能力全部由外置的稳定性管道提供，
 * 不侵入业务方法。实现可脱离容器直接单元测试。
 *
 * @param <C> 业务命令
 * @param <R> 业务返回值
 */
@FunctionalInterface
public interface BusinessHandler<C extends Command, R> {
    R handle(C command, BizContext context);
}
