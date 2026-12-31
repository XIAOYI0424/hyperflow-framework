package io.github.xiaoyi0424.hyperflow.adapters.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 14 · 密钥轮换调度：按密钥登记时间与轮换周期判定到期，
 * 生成待轮换提醒与轮换记录，配合阶段 8 的 `PluginSignatureVerifier` 并行期安全轮换。
 */
public final class KeyRotationScheduler {
    public record KeyEntry(String keyId, Instant registeredAt, int rotationDays, String status) {
    }

    private final Map<String, KeyEntry> keys = new LinkedHashMap<>();
    private final List<String> rotationLog = new ArrayList<>();

    public void register(String keyId, Instant registeredAt, int rotationDays) {
        if (rotationDays <= 0) {
            throw new IllegalArgumentException("rotationDays must be positive");
        }
        keys.put(keyId, new KeyEntry(keyId, registeredAt, rotationDays, "ACTIVE"));
    }

    /** 返回已到期的密钥 ID 列表（到期 = 已登记天数 >= 轮换周期）。 */
    public List<String> dueForRotation(Instant now) {
        List<String> due = new ArrayList<>();
        for (KeyEntry e : keys.values()) {
            long ageDays = (now.toEpochMilli() - e.registeredAt().toEpochMilli()) / 86_400_000L;
            if (ageDays >= e.rotationDays() && "ACTIVE".equals(e.status())) {
                due.add(e.keyId());
            }
        }
        return List.copyOf(due);
    }

    /** 执行轮换：标记旧密钥为 RETIRED 并记录轮换日志。 */
    public boolean rotate(String keyId, Instant now) {
        KeyEntry old = keys.get(keyId);
        if (old == null || !"ACTIVE".equals(old.status())) {
            return false;
        }
        keys.put(keyId, new KeyEntry(keyId, now, old.rotationDays(), "RETIRED"));
        rotationLog.add(keyId + "@" + now);
        return true;
    }

    public List<String> rotationLog() {
        return List.copyOf(rotationLog);
    }

    public String status(String keyId) {
        KeyEntry e = keys.get(keyId);
        return e == null ? "UNKNOWN" : e.status();
    }
}
