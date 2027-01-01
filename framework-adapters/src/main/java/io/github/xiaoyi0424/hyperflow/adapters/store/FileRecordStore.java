package io.github.xiaoyi0424.hyperflow.adapters.store;

import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 补齐阶段 B · 纯 JDK 文件持久化存储适配器：每个表一个文件，
 * 写入采用「临时文件 + 原子替换」，进程重启后数据不丢失。
 *
 * <p>零第三方依赖；记录字段以类型化编码保存（Long/Double/Boolean/String），
 * 可替换为 JDBC 适配器而不改内核契约。
 */
public final class FileRecordStore implements RecordStorePort {
    private final Path rootDir;
    private final Map<String, Map<String, Map<String, Object>>> cache = new ConcurrentHashMap<>();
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
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            if (table.putIfAbsent(id, Map.copyOf(record)) != null) {
                throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
            }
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
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            if (!table.containsKey(id)) {
                throw new IllegalArgumentException("Not found: " + id);
            }
            table.put(id, Map.copyOf(record));
            saveTable(model, table);
        }
    }

    @Override
    public void delete(String model, String id) {
        synchronized (lockFor(model)) {
            Map<String, Map<String, Object>> table = loadTable(model);
            if (table.remove(id) != null) {
                saveTable(model, table);
            }
        }
    }

    private Object lockFor(String model) {
        return tableLocks.computeIfAbsent(model, k -> new Object());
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
                        for (int i = 1; i < cols.length; i++) {
                            int eq = cols[i].indexOf('=');
                            if (eq < 0) {
                                continue;
                            }
                            String key = decode(cols[i].substring(0, eq));
                            record.put(key, decodeValue(cols[i].substring(eq + 1)));
                        }
                        table.put(id, Map.copyOf(record));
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
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Map<String, Object>> entry : table.entrySet()) {
            sb.append(encode(entry.getKey()));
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
