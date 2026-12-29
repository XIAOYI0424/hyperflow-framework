package io.github.xiaoyi0424.hyperflow.spi.event;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;

/**
 * 领域事件处理器 SPI：模块间解耦协作的契约之一（配合 Outbox 可靠投递）。
 *
 * @param <E> 事件类型
 */
public interface EventHandler<E> {
    Class<E> eventType();

    void on(E event, BizContext context);
}
