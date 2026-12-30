package io.github.xiaoyi0424.hyperflow.stability.policy;

import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部化稳定性策略仓库：从 stability/<action>.properties 加载，支持运行时热更新（无需重启）。
 * 策略与业务代码分离，调限流/熔断/开关不改业务代码。
 */
public final class StabilityPolicyRepository implements PolicyPort {
    private final Map<String, Map<String, String>> policies = new ConcurrentHashMap<>();

    public void loadFromClasspath(String action, String resourcePath) {
        Properties props = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalArgumentException("Policy resource not found: " + resourcePath);
            }
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load policy: " + resourcePath, e);
        }
        Map<String, String> map = new ConcurrentHashMap<>();
        props.forEach((k, v) -> map.put(String.valueOf(k), String.valueOf(v)));
        policies.put(action, map);
    }

    /** 热更新单个策略键（模拟配置中心 Push）。 */
    public void set(String action, String key, String value) {
        policies.computeIfAbsent(action, k -> new ConcurrentHashMap<>()).put(key, value);
    }

    @Override
    public Optional<String> get(String action, String key) {
        return Optional.ofNullable(policies.get(action)).map(m -> m.get(key));
    }

    @Override
    public Map<String, String> snapshot(String action) {
        return Map.copyOf(policies.getOrDefault(action, Map.of()));
    }

    public boolean enabled(String action, String key, boolean defaultValue) {
        return get(action, key).map(Boolean::parseBoolean).orElse(defaultValue);
    }

    public double doubleValue(String action, String key, double defaultValue) {
        return get(action, key).map(Double::parseDouble).orElse(defaultValue);
    }
}
