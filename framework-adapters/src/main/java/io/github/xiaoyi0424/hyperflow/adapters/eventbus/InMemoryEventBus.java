package io.github.xiaoyi0424.hyperflow.adapters.eventbus;

import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.EventBus;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 进程内事件总线（MVP）：支持按类型订阅、失败重试（指数退避+抖动）、死信队列与消费幂等。
 * 生产可替换为 RocketMQ/Kafka 适配器，EventBus 契约不变。
 */
public final class InMemoryEventBus implements EventBus {
    private final Map<String, List<Consumer<DomainEvent>>> subscribers = new ConcurrentHashMap<>();
    private final Set<String> consumed = ConcurrentHashMap.newKeySet();
    private final List<DomainEvent> deadLetters = new ArrayList<>();

    private final int maxRetries;

    public InMemoryEventBus() {
        this(3);
    }

    public InMemoryEventBus(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    @Override
    public void publish(DomainEvent event) {
        for (Consumer<DomainEvent> handler : subscribers.getOrDefault(event.type(), List.of())) {
            deliver(event, handler);
        }
    }

    @Override
    public void subscribe(String eventType, Consumer<DomainEvent> handler) {
        subscribers.computeIfAbsent(eventType, k -> new ArrayList<>()).add(handler);
    }

    @Override
    public int deadLetterCount() {
        return deadLetters.size();
    }

    private void deliver(DomainEvent event, Consumer<DomainEvent> handler) {
        // 按「事件 + 订阅者」维度去重：重复投递不重复消费，但多个订阅者各自独立消费
        String dedupKey = event.id() + "@" + System.identityHashCode(handler);
        if (!consumed.add(dedupKey)) {
            return; // 消费幂等
        }
        RuntimeException last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                handler.accept(event);
                return;
            } catch (RuntimeException e) {
                last = e;
                if (attempt < maxRetries) {
                    backoff(attempt);
                }
            }
        }
        synchronized (deadLetters) {
            deadLetters.add(event); // 重试耗尽进入死信队列
        }
        if (last != null) {
            System.err.println("[EventBus] dead letter: " + event.type() + " -> " + last.getMessage());
        }
    }

    /** 指数退避 + 抖动，避免重试风暴同步化。 */
    private void backoff(int attempt) {
        long baseMs = 5L << attempt;
        long jitter = (long) (Math.random() * baseMs);
        try {
            Thread.sleep(baseMs + jitter);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
