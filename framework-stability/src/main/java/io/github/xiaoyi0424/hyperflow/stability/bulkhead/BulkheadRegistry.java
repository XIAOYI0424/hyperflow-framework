package io.github.xiaoyi0424.hyperflow.stability.bulkhead;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** 按分组键（业务线/租户）管理隔离信号量：一组耗尽不影响其他组。 */
public final class BulkheadRegistry {
    private final int maxConcurrentPerGroup;
    private final Map<String, Semaphore> semaphores = new ConcurrentHashMap<>();

    public BulkheadRegistry(int maxConcurrentPerGroup) {
        if (maxConcurrentPerGroup < 1) {
            throw new IllegalArgumentException("maxConcurrentPerGroup must be >= 1");
        }
        this.maxConcurrentPerGroup = maxConcurrentPerGroup;
    }

    public Semaphore acquireSlot(String group) {
        return semaphores.computeIfAbsent(group, k -> new Semaphore(maxConcurrentPerGroup, true));
    }

    public int groupCount() {
        return semaphores.size();
    }
}
