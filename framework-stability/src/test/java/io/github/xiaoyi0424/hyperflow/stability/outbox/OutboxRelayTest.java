package io.github.xiaoyi0424.hyperflow.stability.outbox;

import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutboxRelayTest {

    @Test
    void retriesAfterPublisherRecoveryWithoutLosingMessages() {
        MemOutbox outbox = new MemOutbox();
        outbox.append(new OutboxMessage("m1", "order", "OrderCreated", Map.of("id", 1)));
        List<String> delivered = new ArrayList<>();
        boolean[] mqDown = {true};

        OutboxRelay relay = new OutboxRelay(outbox, msg -> {
            if (mqDown[0]) {
                throw new IllegalStateException("MQ unavailable");
            }
            delivered.add(msg.id());
        });

        assertEquals(0, relay.drainOnce(), "MQ 不可用时消息保留在 outbox");
        assertEquals(1, outbox.pending().size());
        mqDown[0] = false;
        assertEquals(1, relay.drainOnce(), "恢复后补投");
        assertEquals(List.of("m1"), delivered);
        assertEquals(0, outbox.pending().size());
    }

    @Test
    void oneFailedMessageDoesNotBlockOthers() {
        MemOutbox outbox = new MemOutbox();
        outbox.append(new OutboxMessage("m1", "order", "E", Map.of("id", 1)));
        outbox.append(new OutboxMessage("m2", "order", "E", Map.of("id", 2)));
        outbox.append(new OutboxMessage("m3", "order", "E", Map.of("id", 3)));
        java.util.List<String> delivered = new java.util.ArrayList<>();
        OutboxRelay relay = new OutboxRelay(outbox, msg -> {
            if ("m2".equals(msg.id())) {
                throw new IllegalStateException("poison message");
            }
            delivered.add(msg.id());
        });
        assertEquals(2, relay.drainOnce(), "毒消息不阻塞其余消息投递");
        assertEquals(java.util.List.of("m1", "m3"), delivered);
        assertEquals(1, outbox.pending().size(), "失败消息保留待投");
        assertEquals("m2", outbox.pending().get(0).id());
    }

    private static final class MemOutbox implements OutboxPort {
        private final Map<String, OutboxMessage> messages = new LinkedHashMap<>();

        @Override
        public void append(OutboxMessage message) {
            messages.put(message.id(), message);
        }

        @Override
        public List<OutboxMessage> pending() {
            return new ArrayList<>(messages.values());
        }

        @Override
        public void markSent(String id) {
            messages.remove(id);
        }
    }
}
