package io.github.xiaoyi0424.hyperflow.spi.stability;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

/**
 * 管道下一个节点。
 *
 * @param <C> 命令类型
 * @param <R> 返回类型
 */
@FunctionalInterface
public interface PipelineNext<C, R> {
    R proceed(C command, BizContext context);
}
