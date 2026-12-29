package io.github.xiaoyi0424.hyperflow.spi.eventbus;

import java.util.function.Consumer;

/**
 * 领域事件总线端口：支持按事件类型订阅、可靠投递（失败重试退避+抖动）、死信处理。
 * 实现可为进程内（MVP）或 RocketMQ/Kafka（阶段 4+），业务与模块不感知。
 */
public interface EventBus {
    void publish(DomainEvent event);

    void subscribe(String eventType, Consumer<DomainEvent> handler);

    /** 消费失败时的死信队列条目数。 */
    int deadLetterCount();
}
