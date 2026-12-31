package io.github.xiaoyi0424.hyperflow.adapters.governance;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段 11 · 数据生命周期策略：按数据分级配置保留天数与到期动作
 * （归档 / 清理），到期判定可审计，避免敏感数据无限期留存。
 */
public final class DataRetentionPolicy {
    public enum Action {
        ARCHIVE, PURGE
    }

    public record Rule(DataMaskingPolicy.DataLevel level, int retentionDays, Action action) {
    }

    private final List<Rule> rules = new ArrayList<>();

    public void addRule(DataMaskingPolicy.DataLevel level, int retentionDays, Action action) {
        if (retentionDays < 0) {
            throw new IllegalArgumentException("retentionDays must be >= 0");
        }
        rules.add(new Rule(level, retentionDays, action));
    }

    /** 判定某条数据是否到期，到期返回应执行动作，未到期返回空。 */
    public java.util.Optional<Action> actionFor(DataMaskingPolicy.DataLevel level,
                                                Instant createdAt, Instant now) {
        for (Rule rule : rules) {
            if (rule.level() == level) {
                long ageDays = (now.toEpochMilli() - createdAt.toEpochMilli()) / 86_400_000L;
                if (ageDays >= rule.retentionDays()) {
                    return java.util.Optional.of(rule.action());
                }
            }
        }
        return java.util.Optional.empty();
    }

    public List<Rule> rules() {
        return List.copyOf(rules);
    }
}
