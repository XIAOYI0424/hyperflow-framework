package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordChecks;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存存储适配器：MVP 可运行实现；后续可替换为 JDBC/ShardingSphere 适配器而不改内核。
 *
 * <p>补齐阶段 AF~AI：null 值入口明确报错；版本计数 + CAS 乐观锁。
 * <p>补齐阶段 AJ~AK：查询下推（内存过滤 + 排序，语义与引擎一致）；
 * 批量原子写（快照回滚，全部成功或全部不生效）。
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
        // 返回可写副本，与 FileRecordStore / JdbcRecordStore 的契约一致
        return Optional.ofNullable(tables.getOrDefault(model, Map.of()).get(id))
                .map(LinkedHashMap::new);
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

    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        Objects.requireNonNull(query, "query");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> rec : tables.getOrDefault(model, Map.of()).values()) {
            if (query.matches(rec)) {
                out.add(new LinkedHashMap<>(rec));
            }
        }
        if (!query.orders().isEmpty()) {
            out.sort(query.sortComparator());
        }
        return List.copyOf(out);
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        Map<String, Map<String, Map<String, Object>>> tableSnapshots = new LinkedHashMap<>();
        Map<String, Map<String, Long>> versionSnapshots = new LinkedHashMap<>();
        try {
            for (RecordOperation op : operations) {
                RecordChecks.requireNoNullValues(op.model(), op.id(), op.record());
                Map<String, Map<String, Object>> table =
                        tables.computeIfAbsent(op.model(), k -> new ConcurrentHashMap<>());
                if (op.type() == RecordOperation.Type.INSERT && table.containsKey(op.id())) {
                    throw new IllegalArgumentException("Duplicate id: " + op.id() + " in " + op.model());
                }
                if (op.type() != RecordOperation.Type.INSERT && !table.containsKey(op.id())) {
                    throw new IllegalArgumentException("Not found: " + op.id());
                }
                tableSnapshots.computeIfAbsent(op.model(), m -> snapshot(table));
                versionSnapshots.computeIfAbsent(op.model(), m -> new LinkedHashMap<>(versionsFor(m)));
            }
            for (RecordOperation op : operations) {
                Map<String, Map<String, Object>> table =
                        tables.computeIfAbsent(op.model(), k -> new ConcurrentHashMap<>());
                Map<String, Long> tableVersions = versionsFor(op.model());
                switch (op.type()) {
                    case INSERT -> {
                        table.put(op.id(), Map.copyOf(op.record()));
                        tableVersions.put(op.id(), tableVersions.getOrDefault(op.id(), 0L) + 1);
                    }
                    case UPDATE -> {
                        table.put(op.id(), Map.copyOf(op.record()));
                        tableVersions.put(op.id(), tableVersions.getOrDefault(op.id(), 0L) + 1);
                    }
                    case DELETE -> {
                        table.remove(op.id());
                        tableVersions.remove(op.id());
                    }
                    default -> throw new IllegalStateException("Unknown operation type: " + op.type());
                }
            }
        } catch (RuntimeException failure) {
            for (Map.Entry<String, Map<String, Map<String, Object>>> e : tableSnapshots.entrySet()) {
                tables.put(e.getKey(), e.getValue());
            }
            for (Map.Entry<String, Map<String, Long>> e : versionSnapshots.entrySet()) {
                versions.put(e.getKey(), new ConcurrentHashMap<>(e.getValue()));
            }
            throw failure;
        }
    }

    private static Map<String, Map<String, Object>> snapshot(Map<String, Map<String, Object>> table) {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> e : table.entrySet()) {
            copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return copy;
    }

    private Map<String, Long> versionsFor(String model) {
        return versions.computeIfAbsent(model, m -> new ConcurrentHashMap<>());
    }
}
