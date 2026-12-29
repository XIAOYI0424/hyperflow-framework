package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 内存存储适配器：MVP 可运行实现；后续可替换为 JDBC/ShardingSphere 适配器而不改内核。 */
public final class InMemoryRecordStore implements RecordStorePort {
    private final Map<String, Map<String, Map<String, Object>>> tables = new ConcurrentHashMap<>();

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        Map<String, Map<String, Object>> table = tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
        if (table.putIfAbsent(id, Map.copyOf(record)) != null) {
            throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
        }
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
        Map<String, Map<String, Object>> table = tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
        if (!table.containsKey(id)) {
            throw new IllegalArgumentException("Not found: " + id);
        }
        table.put(id, Map.copyOf(record));
    }

    @Override
    public void delete(String model, String id) {
        tables.getOrDefault(model, Map.of()).remove(id);
    }
}
