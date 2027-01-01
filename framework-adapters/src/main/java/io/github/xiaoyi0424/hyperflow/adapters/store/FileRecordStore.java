package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordChecks;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 补齐阶段 B · 纯 JDK 文件持久化存储适配器：每个表一个文件，
 * 写入采用「临时文件 + 原子替换」，进程重启后数据不丢失。
 *
 * <p>零第三方依赖；记录字段以类型化编码保存（Long/Double/Boolean/String），
 * 可替换为 JDBC 适配器而不改内核契约。
 *
 * <p>补齐阶段 AF~AI：null 值入口明确报错；持久化版本号（行首 {@code _v}）+ CAS 乐观锁。
 *
 * <p>补齐阶段 AJ~AK：查询下推——过滤字段首次查询时自动构建惰性二级索引
 * （数值与数值字符串归一化到同一键），写入时增量维护；{@link #find} 按索引求交后
 * 排序返回候选集（权限与投影仍由引擎统一执行）；{@link #batch} 批量原子写——
 * 预检失败不动数据，应用/持久化失败按快照回滚缓存与版本，保证全部成功或全部不生效。
 */
public final class FileRecordStore implements RecordStorePort {
    private static final String VERSION_FIELD = "_v";

    private final Path rootDir;
    private final Map<String, Map<String, Map<String, Object>>> cache = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> versions = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Map<String, Set<String>>>> indexes = new ConcurrentHashMap<>();
    private final Map<String, Object> tableLocks = new ConcurrentHashMap<>();

    public FileRecordStore(Path rootDir) {
        this.rootDir = rootDir;
        try {
            Files.createDirectories(rootDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create data dir: " + rootDir, e);
        }
    }

    @Override
    public void insert(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            if (table.putIfAbsent(id, Map.copyOf(record)) != null) {
                throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
            }
            versionsFor(model).put(id, versionsFor(model).getOrDefault(id, 0L) + 1);
            indexInsert(model, id, record);
            saveTable(model, table);
        }
    }

    @Override
    public Optional<Map<String, Object>> findById(String model, String id) {
        synchronized (lockFor(model)) {
            return Optional.ofNullable(loadTable(model).get(id)).map(LinkedHashMap::new);
        }
    }

    @Override
    public List<Map<String, Object>> findAll(String model) {
        synchronized (lockFor(model)) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> rec : loadTable(model).values()) {
                out.add(new LinkedHashMap<>(rec));
            }
            return List.copyOf(out);
        }
    }

    @Override
    public void update(String model, String id, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            Map<String, Object> old = table.get(id);
            if (old == null) {
                throw new IllegalArgumentException("Not found: " + id);
            }
            table.put(id, Map.copyOf(record));
            versionsFor(model).put(id, versionsFor(model).getOrDefault(id, 0L) + 1);
            indexRemove(model, id, old);
            indexInsert(model, id, record);
            saveTable(model, table);
        }
    }

    @Override
    public void delete(String model, String id) {
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            Map<String, Object> old = table.remove(id);
            if (old != null) {
                versionsFor(model).remove(id);
                indexRemove(model, id, old);
                saveTable(model, table);
            }
        }
    }

    @Override
    public long versionOf(String model, String id) {
        synchronized (lockFor(model)) {
            loadTable(model); // 惰性加载：确保重启后版本缓存从数据文件恢复
            return versionsFor(model).getOrDefault(id, 0L);
        }
    }

    @Override
    public boolean casUpdate(String model, String id, long expectedVersion, Map<String, Object> record) {
        RecordChecks.requireNoNullValues(model, id, record);
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            if (!table.containsKey(id)) {
                return false;
            }
            long current = versionsFor(model).getOrDefault(id, 0L);
            if (current != expectedVersion) {
                return false;
            }
            Map<String, Object> old = table.put(id, Map.copyOf(record));
            versionsFor(model).put(id, current + 1);
            indexRemove(model, id, old);
            indexInsert(model, id, record);
            saveTable(model, table);
            return true;
        }
    }

    @Override
    public List<Map<String, Object>> find(String model, RecordQuery query) {
        Objects.requireNonNull(query, "query");
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            Set<String> candidates = null;
            for (Map.Entry<String, Object> filter : query.filters().entrySet()) {
                Set<String> matched = lookupIds(model, table, filter.getKey(), filter.getValue());
                if (candidates == null) {
                    candidates = new LinkedHashSet<>(matched);
                } else {
                    candidates.retainAll(matched);
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            if (candidates == null) {
                for (Map<String, Object> rec : table.values()) {
                    out.add(new LinkedHashMap<>(rec));
                }
            } else {
                for (String id : candidates) {
                    Map<String, Object> rec = table.get(id);
                    if (rec != null) {
                        out.add(new LinkedHashMap<>(rec));
                    }
                }
            }
            if (!query.orders().isEmpty()) {
                out.sort(query.sortComparator());
            }
            return List.copyOf(out);
        }
    }

    @Override
    public void batch(List<RecordOperation> operations) {
        Objects.requireNonNull(operations, "operations");
        if (operations.isEmpty()) {
            return;
        }
        // 多模型批写：按模型名排序依次持有全部触及表锁（与单表操作同锁序，无死锁）
        Set<String> touchedModels = new TreeSet<>();
        for (RecordOperation op : operations) {
            touchedModels.add(op.model());
        }
        withTableLocks(touchedModels.iterator(), () -> executeBatch(operations));
    }

    private void withTableLocks(Iterator<String> models, Runnable action) {
        if (!models.hasNext()) {
            action.run();
            return;
        }
        synchronized (lockFor(models.next())) {
            withTableLocks(models, action);
        }
    }

    /** 已持有全部触及表锁：预检 → 快照 → 应用 → 持久化，任何失败按快照回滚。 */
    private void executeBatch(List<RecordOperation> operations) {
        Map<String, Map<String, Map<String, Object>>> tableSnapshots = new LinkedHashMap<>();
        Map<String, Map<String, Long>> versionSnapshots = new LinkedHashMap<>();
        try {
            // 1. 预检：null 值、重复、不存在——失败不动任何数据
            for (RecordOperation op : operations) {
                RecordChecks.requireNoNullValues(op.model(), op.id(), op.record());
                Map<String, Map<String, Object>> table = loadTable(op.model());
                if (op.type() == RecordOperation.Type.INSERT && table.containsKey(op.id())) {
                    throw new IllegalArgumentException("Duplicate id: " + op.id() + " in " + op.model());
                }
                if (op.type() != RecordOperation.Type.INSERT && !table.containsKey(op.id())) {
                    throw new IllegalArgumentException("Not found: " + op.id());
                }
            }
            // 2. 快照触及表的缓存数据与版本计数
            for (RecordOperation op : operations) {
                tableSnapshots.computeIfAbsent(op.model(), m -> deepCopy(loadTable(m)));
                versionSnapshots.computeIfAbsent(op.model(), m -> new LinkedHashMap<>(versionsFor(m)));
            }
            // 3. 应用到缓存
            for (RecordOperation op : operations) {
                Map<String, Map<String, Object>> table = loadTable(op.model());
                Map<String, Long> tableVersions = versionsFor(op.model());
                switch (op.type()) {
                    case INSERT -> {
                        table.put(op.id(), Map.copyOf(op.record()));
                        tableVersions.put(op.id(), tableVersions.getOrDefault(op.id(), 0L) + 1);
                        indexInsert(op.model(), op.id(), op.record());
                    }
                    case UPDATE -> {
                        Map<String, Object> old = table.put(op.id(), Map.copyOf(op.record()));
                        tableVersions.put(op.id(), tableVersions.getOrDefault(op.id(), 0L) + 1);
                        indexRemove(op.model(), op.id(), old);
                        indexInsert(op.model(), op.id(), op.record());
                    }
                    case DELETE -> {
                        Map<String, Object> old = table.remove(op.id());
                        tableVersions.remove(op.id());
                        indexRemove(op.model(), op.id(), old);
                    }
                    default -> throw new IllegalStateException("Unknown operation type: " + op.type());
                }
            }
            // 4. 逐表持久化（单表替换是原子操作）
            for (String model : tableSnapshots.keySet()) {
                saveTable(model, loadTable(model));
            }
        } catch (RuntimeException failure) {
            // 5. 回滚：恢复数据与版本快照，丢弃触及模型的惰性索引（下次查询自动重建）
            for (Map.Entry<String, Map<String, Map<String, Object>>> e : tableSnapshots.entrySet()) {
                cache.put(e.getKey(), e.getValue());
            }
            for (Map.Entry<String, Map<String, Long>> e : versionSnapshots.entrySet()) {
                versions.put(e.getKey(), new ConcurrentHashMap<>(e.getValue()));
            }
            for (String model : tableSnapshots.keySet()) {
                indexes.remove(model);
            }
            throw failure;
        }
    }

    private static Map<String, Map<String, Object>> deepCopy(Map<String, Map<String, Object>> table) {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> e : table.entrySet()) {
            copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return copy;
    }

    // ---------------------------------------------------------------- 惰性索引

    /** 过滤字段的惰性二级索引：首次查询全量构建，写入时增量维护。 */
    private Map<String, Set<String>> indexFor(String model, String field) {
        return indexes
                .computeIfAbsent(model, m -> new ConcurrentHashMap<>())
                .computeIfAbsent(field, f -> {
                    Map<String, Set<String>> index = new ConcurrentHashMap<>();
                    synchronized (lockFor(model)) {
                        for (Map.Entry<String, Map<String, Object>> e : loadTable(model).entrySet()) {
                            Object value = e.getValue().get(f);
                            if (value != null) {
                                index.computeIfAbsent(normalizeKey(value), k -> ConcurrentHashMap.newKeySet())
                                        .add(e.getKey());
                            }
                        }
                    }
                    return index;
                });
    }

    private Set<String> lookupIds(String model, Map<String, Map<String, Object>> table,
                                  String field, Object expected) {
        if (expected == null) {
            Set<String> ids = new LinkedHashSet<>();
            for (Map.Entry<String, Map<String, Object>> e : table.entrySet()) {
                if (e.getValue().get(field) == null) {
                    ids.add(e.getKey());
                }
            }
            return ids;
        }
        Set<String> ids = indexFor(model, field).get(normalizeKey(expected));
        return ids == null ? Set.of() : Set.copyOf(ids);
    }

    private void indexInsert(String model, String id, Map<String, Object> record) {
        Map<String, Map<String, Set<String>>> modelIndexes = indexes.get(model);
        if (modelIndexes == null) {
            return;
        }
        for (Map.Entry<String, Map<String, Set<String>>> e : modelIndexes.entrySet()) {
            Object value = record.get(e.getKey());
            if (value != null) {
                e.getValue().computeIfAbsent(normalizeKey(value), k -> ConcurrentHashMap.newKeySet()).add(id);
            }
        }
    }

    private void indexRemove(String model, String id, Map<String, Object> oldRecord) {
        Map<String, Map<String, Set<String>>> modelIndexes = indexes.get(model);
        if (modelIndexes == null || oldRecord == null) {
            return;
        }
        for (Map.Entry<String, Map<String, Set<String>>> e : modelIndexes.entrySet()) {
            Object value = oldRecord.get(e.getKey());
            if (value != null) {
                Set<String> ids = e.getValue().get(normalizeKey(value));
                if (ids != null) {
                    ids.remove(id);
                }
            }
        }
    }

    /** 索引键归一化：整数与数值字符串收敛到同一键（10 / 10.0 / "10" 均为 "10"）。 */
    private static String normalizeKey(Object value) {
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return d == Math.floor(d) && !Double.isInfinite(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return String.valueOf(value);
    }

    // ---------------------------------------------------------------- 持久化

    private Object lockFor(String model) {
        return tableLocks.computeIfAbsent(model, k -> new Object());
    }

    private Map<String, Long> versionsFor(String model) {
        return versions.computeIfAbsent(model, m -> new ConcurrentHashMap<>());
    }

    private Map<String, Map<String, Object>> loadTable(String model) {
        return cache.computeIfAbsent(model, m -> {
            Map<String, Map<String, Object>> table = new LinkedHashMap<>();
            Path file = tableFile(m);
            if (Files.exists(file)) {
                try {
                    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                        if (line.isBlank()) {
                            continue;
                        }
                        String[] cols = line.split("\t");
                        String id = decode(cols[0]);
                        Map<String, Object> record = new LinkedHashMap<>();
                        long version = 0L;
                        for (int i = 1; i < cols.length; i++) {
                            if (cols[i].startsWith(VERSION_FIELD + "=")) {
                                version = (Long) decodeValue(cols[i].substring(VERSION_FIELD.length() + 1));
                                continue;
                            }
                            int eq = cols[i].indexOf('=');
                            if (eq < 0) {
                                continue;
                            }
                            String key = decode(cols[i].substring(0, eq));
                            record.put(key, decodeValue(cols[i].substring(eq + 1)));
                        }
                        table.put(id, Map.copyOf(record));
                        if (version > 0) {
                            versionsFor(m).put(id, version);
                        }
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed to read table: " + file, e);
                }
            }
            return table;
        });
    }

    private void saveTable(String model, Map<String, Map<String, Object>> table) {
        Path file = tableFile(model);
        Map<String, Long> tableVersions = versionsFor(model);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Map<String, Object>> entry : table.entrySet()) {
            sb.append(encode(entry.getKey()));
            sb.append('\t').append(VERSION_FIELD).append("=L:")
                    .append(tableVersions.getOrDefault(entry.getKey(), 0L));
            for (Map.Entry<String, Object> field : entry.getValue().entrySet()) {
                if (field.getValue() == null) {
                    continue;
                }
                sb.append('\t').append(encode(field.getKey())).append('=')
                        .append(encodeValue(field.getValue()));
            }
            sb.append('\n');
        }
        // 唯一临时文件名 + 有限重试，规避 Windows 下共享 .tmp 与短暂文件锁引发的 AccessDeniedException
        Path tmp = file.resolveSibling(file.getFileName() + "." + Thread.currentThread().getId()
                + "-" + System.nanoTime() + ".tmp");
        try {
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            IOException last = null;
            for (int attempt = 0; attempt < 5; attempt++) {
                try {
                    try {
                        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                    return;
                } catch (IOException e) {
                    last = e;
                    try {
                        Thread.sleep(5L * (attempt + 1));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new UncheckedIOException("Failed to persist table: " + file, new IOException(ie));
                    }
                }
            }
            throw last;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to persist table: " + file, e);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 已被 move 消费或清理失败均可忽略
            }
        }
    }

    private Path tableFile(String model) {
        return rootDir.resolve(model + ".dat");
    }

    private static String encode(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String s) {
        return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
    }

    private static String encodeValue(Object value) {
        if (value instanceof Long l) {
            return "L:" + l;
        }
        if (value instanceof Integer i) {
            return "L:" + i.longValue();
        }
        if (value instanceof Double d) {
            return "D:" + d;
        }
        if (value instanceof Float f) {
            return "D:" + f.doubleValue();
        }
        if (value instanceof Boolean b) {
            return "B:" + b;
        }
        return "S:" + encode(String.valueOf(value));
    }

    private static Object decodeValue(String raw) {
        if (raw.startsWith("L:")) {
            return Long.parseLong(raw.substring(2));
        }
        if (raw.startsWith("D:")) {
            return Double.parseDouble(raw.substring(2));
        }
        if (raw.startsWith("B:")) {
            return Boolean.parseBoolean(raw.substring(2));
        }
        if (raw.startsWith("S:")) {
            return decode(raw.substring(2));
        }
        return raw;
    }
}
