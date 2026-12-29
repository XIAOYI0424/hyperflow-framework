package io.github.xiaoyi0424.hyperflow.spi.stability;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

/**
 * 稳定性管道阶段 SPI。
 * 每个横切能力（超时/舱壁/限流/熔断/幂等/鉴权/事务/审计）实现此接口，
 * 由装配器按显式 order 编排，独立开关、独立降级、可替换。
 */
public interface StabilityStage {
    String name();

    int order();

    <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next);
}
