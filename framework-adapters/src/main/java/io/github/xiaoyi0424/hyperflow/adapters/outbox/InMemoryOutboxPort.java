package io.github.xiaoyi0424.hyperflow.adapters.outbox;

import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 内存发件箱适配器（MVP）；可替换为「与业务库同事务」的 JDBC 实现。 */
public final class InMemoryOutboxPort implements OutboxPort {
    private final Map<String, OutboxMessage> messages = new LinkedHashMap<>();

    @Override
    public synchronized void append(OutboxMessage message) {
        messages.put(message.id(), message);
    }

    @Override
    public synchronized List<OutboxMessage> pending() {
        return new ArrayList<>(messages.values());
    }

    @Override
    public synchronized void markSent(String id) {
        messages.remove(id);
    }

    public synchronized int pendingSize() {
        return messages.size();
    }
}
