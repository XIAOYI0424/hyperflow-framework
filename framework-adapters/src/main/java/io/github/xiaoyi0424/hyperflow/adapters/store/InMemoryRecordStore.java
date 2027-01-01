package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordChecks;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存存储适配器：MVP 可运行实现；后续可替换为 JDBC/ShardingSphere 适配器而不改内核。
 *
 * <p>补齐阶段 AF~AI 增强：null 值在入口处给出字段级明确报错；
 * 每条记录维护内存版本号，支持 CAS 乐观锁更新。
 */
public final class InMemoryRecordStore implements RecordStorePort {
    private final Map<String, Map<String, Map<String, Object>>> tables = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> versions = new ConcurrentHashMap<>();

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        Map<String, Map<String, Object>> table = tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
        if (table.putIfAbsent(id, Map.copyOf(record)) != null) {
            throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
        }
        versionsFor(model).put(id, versionsFor(model).getOrDefault(id, 0L) + 1);
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        return Optional.ofNullable(tables.getOrDefault(model, Map.of()).get(id));
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> rec : tables.getOrDefault(model, Map.of()).values()) {
            out.add(new LinkedHashMap<>(rec));
        }
        return List.copyOf(out);
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        Map<String, Map<String, Object>> table = tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
        if (!table.containsKey(id)) {
            throw new IllegalArgumentException("Not found: " + id);
        }
        table.put(id, Map.copyOf(record));
        versionsFor(model).put(id, versionsFor(model).getOrDefault(id, 0L) + 1);
    }

    @Override
    public void delete(String model, String id) {
        tables.getOrDefault(model, Map.of()).remove(id);
        versionsFor(model).remove(id);
    }

    @Override
    public long versionOf(String model, String id) {
        return versionsFor(model).getOrDefault(id, 0L);
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        Map<String, Map<String, Object>> table = tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
        if (!table.containsKey(id)) {
            return false;
        }
        long current = versionsFor(model).getOrDefault(id, 0L);
        if (current != expectedVersion) {
            return false;
        }
        table.put(id, Map.copyOf(record));
        versionsFor(model).put(id, current + 1);
        return true;
    }

    private Map<String, Long> versionsFor(String model) {
        return versions.computeIfAbsent(model, m -> new ConcurrentHashMap<>());
    }
}
