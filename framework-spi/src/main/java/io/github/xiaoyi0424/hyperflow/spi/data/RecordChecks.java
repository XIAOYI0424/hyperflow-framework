package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.Map;

/**
 * 存储写入前置检查：null 值在存储入口处给出<b>字段级</b>明确报错，
 * 而不是 {@code Map.copyOf} 的裸 NPE——答题系统实测中发现该陷阱
 * （{@code submitted_at: null} 直接抛 NPE，无法定位业务原因）。
 */
public final class RecordChecks {

    private RecordChecks() {
    }

    /** 校验记录不含 null 值，违反时抛出带字段名的 IllegalArgumentException。 */
    public static void requireNoNullValues(String model, String id, Map<String, Object> record) {
        if (record == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : record.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("Null value not allowed for field: " + entry.getKey()
                        + " (model=" + model + ", id=" + id
                        + "); use an empty value or omit the field");
            }
        }
    }
}
