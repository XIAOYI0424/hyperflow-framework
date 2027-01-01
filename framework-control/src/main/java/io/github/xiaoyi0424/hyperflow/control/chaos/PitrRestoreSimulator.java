package io.github.xiaoyi0424.hyperflow.control.chaos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 补齐阶段 T · PITR（全量备份 + 增量归档）恢复演练本地模拟内核：
 * 按时间点记录全量快照与增量事件，模拟误删后恢复到故障点前 T-1s，
 * 产出可归档的 RPO / RTO 与恢复记录数证据。
 *
 * <p>真实集群 PITR 由 DBA/基础设施执行；此内核提供可复现的本地演练脚手架与证据结构。
 */
public final class PitrRestoreSimulator {
    public record WalEntry(long timestampSec, String operation, String key, String value) {
    }

    public record RestoreReport(boolean success, long rpoSeconds, long rtoMs,
                                int restoredRecords, String note) {
    }

    private final Map<String, String> fullBackup = new LinkedHashMap<>();
    private final List<WalEntry> wal = new ArrayList<>();
    private long clockSec = 1_000_000L;

    /** 建立全量备份快照。 */
    public void fullBackup(Map<String, String> data) {
        fullBackup.clear();
        fullBackup.putAll(data);
        wal.clear();
    }

    /** 写入一条增量归档（WAL/binlog）。 */
    public void appendWal(String operation, String key, String value) {
        wal.add(new WalEntry(clockSec++, operation, key, value));
    }

    public long nowSec() {
        return clockSec;
    }

    /**
     * 模拟在 faultSec 发生误删，恢复到故障点之前（重放全量备份 + 所有 timestamp < faultSec 的增量事件）。
     * 误删事件本身时间戳 = faultSec，不被重放；其前一条有效事件被保留。
     */
    public RestoreReport restoreTo(long faultSec) {
        long start = System.nanoTime();
        Map<String, String> restored = replayBefore(faultSec);
        long rtoMs = (System.nanoTime() - start) / 1_000_000L;
        long rpoSeconds = Math.max(0, clockSec - 1 - (faultSec - 1));
        return new RestoreReport(true, rpoSeconds, rtoMs, restored.size(),
                "restored to before T=" + faultSec);
    }

    public Map<String, String> restoredSnapshot(long faultSec) {
        return replayBefore(faultSec);
    }

    private Map<String, String> replayBefore(long faultSec) {
        Map<String, String> restored = new LinkedHashMap<>(fullBackup);
        for (WalEntry e : wal) {
            if (e.timestampSec() >= faultSec) {
                continue;
            }
            switch (e.operation()) {
                case "INSERT", "UPDATE" -> restored.put(e.key(), e.value());
                case "DELETE" -> restored.remove(e.key());
                default -> { /* 忽略未知操作 */ }
            }
        }
        return restored;
    }
}
