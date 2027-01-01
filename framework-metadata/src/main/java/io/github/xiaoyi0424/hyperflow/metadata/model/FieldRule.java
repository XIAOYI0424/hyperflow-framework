package io.github.xiaoyi0424.hyperflow.metadata.model;

import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 字段级校验规则：声明式约束业务取值，由 CrudEngine 在写入前统一执行。
 * 支持数值范围（min/max）、枚举（enumValues）、字符串长度（minLength/maxLength）与正则（pattern）。
 */
public record FieldRule(
        Double min,
        Double max,
        Set<String> enumValues,
        String pattern,
        Integer minLength,
        Integer maxLength) {

    public FieldRule {
        enumValues = enumValues == null ? Set.of() : Set.copyOf(enumValues);
        if (min != null && max != null && min > max) {
            throw new IllegalArgumentException("FieldRule min must be <= max");
        }
        if (minLength != null && minLength < 0) {
            throw new IllegalArgumentException("FieldRule minLength must be >= 0");
        }
        if (maxLength != null && maxLength < 0) {
            throw new IllegalArgumentException("FieldRule maxLength must be >= 0");
        }
        if (minLength != null && maxLength != null && minLength > maxLength) {
            throw new IllegalArgumentException("FieldRule minLength must be <= maxLength");
        }
        if (pattern != null) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("Invalid field rule pattern: " + pattern, e);
            }
        }
    }

    public boolean hasNumericBound() {
        return min != null || max != null;
    }

    public boolean hasTextConstraint() {
        return pattern != null || minLength != null || maxLength != null;
    }

    /** 校验单个非空字段值，违反规则抛出 IllegalArgumentException。 */
    public void validate(String fieldName, Object value) {
        if (value == null) {
            return;
        }
        if (!enumValues.isEmpty() && !enumValues.contains(String.valueOf(value))) {
            throw new IllegalArgumentException("Field " + fieldName + " must be one of " + enumValues);
        }
        if (value instanceof Number number) {
            double numeric = number.doubleValue();
            if (min != null && numeric < min) {
                throw new IllegalArgumentException("Field " + fieldName + " must be >= " + min);
            }
            if (max != null && numeric > max) {
                throw new IllegalArgumentException("Field " + fieldName + " must be <= " + max);
            }
        }
        if (value instanceof String text) {
            if (minLength != null && text.length() < minLength) {
                throw new IllegalArgumentException("Field " + fieldName + " length must be >= " + minLength);
            }
            if (maxLength != null && text.length() > maxLength) {
                throw new IllegalArgumentException("Field " + fieldName + " length must be <= " + maxLength);
            }
            if (pattern != null && !Pattern.compile(pattern).matcher(text).matches()) {
                throw new IllegalArgumentException("Field " + fieldName + " must match pattern " + pattern);
            }
        }
    }
}
