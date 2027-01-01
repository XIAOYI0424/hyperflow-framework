package io.github.xiaoyi0424.hyperflow.adapters.prod;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生产运行配置加载器：把 JSON 配置文件解析为 {@link ProdRuntimeConfig}，
 * 使生产部署无需编写 Java 装配代码。
 *
 * <pre>
 * {
 *   "shards": [{"url": "jdbc:hsqldb:file:data/db", "user": "sa", "password": ""}],
 *   "useReplicaReads": false,
 *   "redis": {"host": "127.0.0.1", "port": 6379, "timeoutMs": 2000},
 *   "nacos": {"baseUrl": "http://127.0.0.1:8848", "group": "DEFAULT_GROUP", "tenant": ""},
 *   "event": {"endpointUrl": "http://127.0.0.1:9000/events", "timeoutMs": 3000},
 *   "shenYu": {"baseUrl": "http://127.0.0.1:9095", "token": "secret", "upstream": "127.0.0.1:8080", "grayWeight": 30}
 * }
 * </pre>
 */
public final class ProdConfigLoader {

    private ProdConfigLoader() {
    }

    public static ProdRuntimeConfig load(Path file) throws IOException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static ProdRuntimeConfig parse(String json) {
        Map<String, Object> root = asMap(JsonCodec.parse(json), "config");
        List<DataSource> shards = new ArrayList<>();
        Object rawShards = root.get("shards");
        if (!(rawShards instanceof List<?> shardList) || shardList.isEmpty()) {
            throw new IllegalArgumentException("config.shards must be a non-empty array");
        }
        for (Object rawShard : shardList) {
            Map<String, Object> shard = asMap(rawShard, "shard");
            shards.add(new SimpleJdbcDataSource(
                    required(shard, "url", "shard"),
                    stringValue(shard.get("user")),
                    stringValue(shard.get("password"))));
        }
        Map<String, Object> redis = section(root, "redis");
        Map<String, Object> nacos = section(root, "nacos");
        Map<String, Object> event = section(root, "event");
        Map<String, Object> shenYu = section(root, "shenYu");
        return new ProdRuntimeConfig(
                shards,
                boolValue(root.get("useReplicaReads"), false),
                required(redis, "host", "redis"),
                intValue(redis.get("port"), 6379),
                intValue(redis.get("timeoutMs"), 2000),
                required(nacos, "baseUrl", "nacos"),
                stringOrDefault(nacos.get("group"), "DEFAULT_GROUP"),
                stringValue(nacos.get("tenant")),
                required(event, "endpointUrl", "event"),
                Duration.ofMillis(intValue(event.get("timeoutMs"), 3000)),
                required(shenYu, "baseUrl", "shenYu"),
                stringValue(shenYu.get("token")),
                stringOrDefault(shenYu.get("upstream"), "127.0.0.1:8080"),
                intValue(shenYu.get("grayWeight"), 100));
    }

    private static Map<String, Object> section(Map<String, Object> root, String name) {
        Object value = root.get(name);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("config." + name + " must be a JSON object");
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static Map<String, Object> asMap(Object raw, String what) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object for " + what);
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static String required(Map<String, Object> map, String key, String section) {
        String value = stringValue(map.get(key));
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required config: " + section + "." + key);
        }
        return value;
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String stringOrDefault(Object value, String defaultValue) {
        String text = stringValue(value);
        return text == null || text.isBlank() ? defaultValue : text;
    }

    private static boolean boolValue(Object value, boolean defaultValue) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return "true".equalsIgnoreCase(text.trim());
        }
        return defaultValue;
    }

    private static int intValue(Object value, int defaultValue) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Integer.parseInt(text.trim());
        }
        return defaultValue;
    }
}
