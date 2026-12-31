package io.github.xiaoyi0424.hyperflow.adapters.governance;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 阶段 11 · 数据分级与出口脱敏：PUBLIC / INTERNAL / SENSITIVE / SECRET 四级，
 * 敏感级字段在框架出口统一脱敏，业务代码不手写脱敏逻辑，避免遗漏。
 */
public final class DataMaskingPolicy {
    public enum DataLevel {
        PUBLIC, INTERNAL, SENSITIVE, SECRET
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
