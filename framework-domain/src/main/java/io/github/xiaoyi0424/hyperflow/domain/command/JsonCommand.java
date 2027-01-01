package io.github.xiaoyi0424.hyperflow.domain.command;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通用 JSON 业务命令：把 HTTP/JSON 等通用入口的请求体包装为 Command。
 *
 * <p>不需要强类型命令的业务处理器可直接实现
 * {@code BusinessHandler<JsonCommand, R>}；需要强类型命令时由接入层提供
 * 解码器把 {@code JsonCommand} 转换为具体命令对象。
 */
public final class JsonCommand implements Command {
    private final Map<String, Object> body;

    public JsonCommand(Map<String, Object> body) {
        this.body = body == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(body));
    }

    public Map<String, Object> body() {
        return body;
    }

    public String string(String key) {
        Object value = body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public String requiredString(String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException("Missing required field: " + key);
        }
        return String.valueOf(value);
    }

    public long requiredLong(String key) {
        Object value = body.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid long field: " + key);
            }
        }
        throw new IllegalArgumentException("Missing required long field: " + key);
    }

    public boolean booleanValue(String key, boolean defaultValue) {
        Object value = body.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return "true".equalsIgnoreCase(text.trim());
        }
        return defaultValue;
    }
}
