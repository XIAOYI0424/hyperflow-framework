package io.github.xiaoyi0424.hyperflow.adapters.governance;

import io.github.xiaoyi0424.hyperflow.spi.governance.FieldMasker;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 11 · 数据分级与出口脱敏：PUBLIC / INTERNAL / SENSITIVE / SECRET 四级，
 * 敏感级字段在框架出口统一脱敏，业务代码不手写脱敏逻辑，避免遗漏。
 * 实现 SPI FieldMasker，供 CrudEngine 在投影出口统一接入。
 */
public final class DataMaskingPolicy implements FieldMasker {
    public enum DataLevel {
        PUBLIC, INTERNAL, SENSITIVE, SECRET
    }

    private final Map<String, DataLevel> configuredLevels;

    /** 无配置策略（或用作工具类直接调用 mask(record, levels)）。 */
    public DataMaskingPolicy() {
        this.configuredLevels = Map.of();
    }

    /** 配置字段分级后作为 FieldMasker 接入 CrudEngine 出口。 */
    public DataMaskingPolicy(Map<String, DataLevel> levels) {
        this.configuredLevels = levels == null ? Map.of() : Map.copyOf(levels);
    }

    /** SPI FieldMasker 实现：按配置的分级执行脱敏。 */
    @Override
    public Map<String, Object> mask(Map<String, Object> record) {
        return mask(record, configuredLevels);
    }

    /** 按字段名登记数据分级。 */
    public Map<String, Object> mask(Map<String, Object> record, Map<String, DataLevel> levels) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : record.entrySet()) {
            DataLevel level = levels.getOrDefault(e.getKey(), DataLevel.INTERNAL);
            Object value = e.getValue();
            if (value instanceof String s) {
                if (level == DataLevel.SECRET) {
                    out.put(e.getKey(), "******");
                } else if (level == DataLevel.SENSITIVE) {
                    out.put(e.getKey(), maskSensitive(s));
                } else {
                    out.put(e.getKey(), s);
                }
            } else {
                out.put(e.getKey(), value == null ? null : (level == DataLevel.SECRET ? "******" : value));
            }
        }
        return out;
    }

    private static String maskSensitive(String value) {
        if (value.length() <= 4) {
            return "**";
        }
        int keepHead = value.length() >= 7 ? 3 : 1;
        int keepTail = Math.min(2, value.length() - keepHead);
        return value.substring(0, keepHead) + "****"
                + value.substring(value.length() - keepTail);
    }
}
