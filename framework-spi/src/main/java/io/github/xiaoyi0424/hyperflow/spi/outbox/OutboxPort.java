package io.github.xiaoyi0424.hyperflow.spi.outbox;

import java.util.List;

/**
 * 事务性发件箱端口：与业务数据在同一本地事务写入，由 OutboxRelay 可靠投递。
 * 消除「事务未提交先发消息」与「提交后崩溃丢消息」两类事故。
 */
public interface OutboxPort {
    void append(OutboxMessage message);

    List<OutboxMessage> pending();

    void markSent(String id);
}
