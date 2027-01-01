package io.github.xiaoyi0424.hyperflow.adapters.sequencer;

import io.github.xiaoyi0424.hyperflow.spi.data.SequencerPort;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 内存序列器：测试与内存存储场景使用；重启即重置。 */
public final class InMemorySequencer implements SequencerPort {
    private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();

    @Override
    public long next(String name) {
        return counters.computeIfAbsent(name, k -> new AtomicLong()).incrementAndGet();
    }

    @Override
    public long current(String name) {
        AtomicLong counter = counters.get(name);
        return counter == null ? 0L : counter.get();
    }
}
