package io.github.xiaoyi0424.hyperflow.adapters.eventbus;

import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryEventBusTest {

    @Test
    void multipleSubscribersEachReceiveOnceAndRedeliveryIsIdempotent() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<String> a = new ArrayList<>();
        List<String> b = new ArrayList<>();
        bus.subscribe("OrderCreated", e -> a.add(e.id()));
        bus.subscribe("OrderCreated", e -> b.add(e.id()));

        DomainEvent event = new DomainEvent("e1", "OrderCreated", "o1", Map.of("id", 1));
        bus.publish(event);
        bus.publish(event); // 重复投递

        assertEquals(List.of("e1"), a, "订阅者 A 仅消费一次");
        assertEquals(List.of("e1"), b, "订阅者 B 独立消费一次");
    }

    @Test
    void retriesThenDeadLettersOnPersistentFailure() {
        InMemoryEventBus bus = new InMemoryEventBus(2);
        AtomicInteger attempts = new AtomicInteger();
        bus.subscribe("Fail", e -> {
            attempts.incrementAndGet();
            throw new RuntimeException("boom");
        });
        bus.publish(new DomainEvent("e2", "Fail", "a1", Map.of()));
        assertEquals(3, attempts.get(), "首次 + 2 次重试");
        assertEquals(1, bus.deadLetterCount(), "重试耗尽进入死信");
    }

    @Test
    void eventTypeIsolationAndNoSubscriber() {
        InMemoryEventBus bus = new InMemoryEventBus();
        List<String> received = new ArrayList<>();
        bus.subscribe("TypeA", e -> received.add(e.id()));
        bus.publish(new DomainEvent("e-a", "TypeA", "a1", Map.of()));
        bus.publish(new DomainEvent("e-b", "TypeB", "b1", Map.of())); // 无订阅者
        assertEquals(List.of("e-a"), received, "仅投递给匹配类型订阅者");
        assertEquals(0, bus.deadLetterCount());
    }

    @Test
    void succeedsOnRetry() {
        InMemoryEventBus bus = new InMemoryEventBus(3);
        AtomicInteger attempts = new AtomicInteger();
        bus.subscribe("Flaky", e -> {
            if (attempts.incrementAndGet() < 2) {
                throw new RuntimeException("transient");
            }
        });
        bus.publish(new DomainEvent("e3", "Flaky", "a1", Map.of()));
        assertEquals(2, attempts.get());
        assertEquals(0, bus.deadLetterCount());
    }
}
