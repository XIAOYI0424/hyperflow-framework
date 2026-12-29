package io.github.xiaoyi0424.hyperflow.spi.eventbus;

import java.util.Map;

/**
 * 领域事件：模块间异步协作的唯一契约载体，禁止跨模块直接调用实现或跨库 JOIN。
 */
public record DomainEvent(String id, String type, String aggregateId, Map<String, Object> payload) {
    public DomainEvent {
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }
}
