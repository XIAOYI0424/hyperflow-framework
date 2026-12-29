package io.github.xiaoyi0424.hyperflow.spi.outbox;

import java.util.Map;

/**
 * 发件箱消息：不可变，携带幂等键供消费端去重。
 */
public record OutboxMessage(String id, String topic, String eventType, Map<String, Object> payload) {
    public OutboxMessage {
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }
}
