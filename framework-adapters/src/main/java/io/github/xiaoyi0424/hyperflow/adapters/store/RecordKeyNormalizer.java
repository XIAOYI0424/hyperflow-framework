package io.github.xiaoyi0424.hyperflow.adapters.store;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * 索引键归一化（内存 / 文件 / JDBC 存储共用）：整数、小数与数值字符串收敛到同一键
 * （{@code 10 / 10.0 / "10" / "10.0"} 均为 {@code "10"}），{@code null} 统一归一为空串，
 * 避免不同存储实现因 {@code "null"} 与 {@code ""} 的分歧导致查询结果不一致。
 *
 * <p>使用 {@link BigDecimal} 而非 {@code double} 转换，避免大整数（超过 2^53）精度丢失。
 */
final class RecordKeyNormalizer {

    private static final Pattern NUMERIC = Pattern.compile("[+-]?\\d+(\\.\\d+)?");

    private RecordKeyNormalizer() {
    }

    static String normalizeKey(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Number n) {
            return normalizeNumber(n);
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            return NUMERIC.matcher(trimmed).matches() ? normalizeNumber(new BigDecimal(trimmed)) : s;
        }
        return String.valueOf(value);
    }

    private static String normalizeNumber(Number n) {
        if ((n instanceof Double d && !Double.isFinite(d))
                || (n instanceof Float f && !Float.isFinite(f))) {
            return String.valueOf(n);
        }
        BigDecimal bd = (n instanceof BigDecimal b ? b : new BigDecimal(n.toString())).stripTrailingZeros();
        if (bd.scale() <= 0) {
            try {
                return String.valueOf(bd.longValueExact());
            } catch (ArithmeticException ignored) {
                return bd.toPlainString();
            }
        }
        return bd.toPlainString();
    }
}
