package io.github.xiaoyi0424.hyperflow.adapters.sequencer;

import io.github.xiaoyi0424.hyperflow.spi.data.SequencerPort;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件持久化序列器：每个命名序列单调递增并落盘（临时文件 + 原子替换），
 * 进程重启后不回退、不重复。与 {@code FileRecordStore} 同为纯 JDK 实现，
 * 业务主键不再自管 AtomicLong + 重启扫描 maxId（答题系统实测样板之一）。
 */
public final class FileSequencer implements SequencerPort {
    private final Path file;
    private final Map<String, Long> counters = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    public FileSequencer(Path file) {
        this.file = file;
        load();
    }

    @Override
    public long next(String name) {
        synchronized (lock) {
            long value = counters.getOrDefault(name, 0L) + 1;
            counters.put(name, value);
            persist();
            return value;
        }
    }

    @Override
    public long current(String name) {
        synchronized (lock) {
            return counters.getOrDefault(name, 0L);
        }
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    counters.put(line.substring(0, eq), Long.parseLong(line.substring(eq + 1)));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read sequencer: " + file, e);
        }
    }

    private void persist() {
        StringBuilder sb = new StringBuilder();
        new LinkedHashMap<>(counters).forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        Path tmp = file.resolveSibling(file.getFileName() + "." + Thread.currentThread().getId()
                + "-" + System.nanoTime() + ".tmp");
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to persist sequencer: " + file, e);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 已被 move 消费或清理失败均可忽略
            }
        }
    }
}
