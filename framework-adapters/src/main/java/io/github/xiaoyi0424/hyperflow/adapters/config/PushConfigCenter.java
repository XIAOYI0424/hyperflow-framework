package io.github.xiaoyi0424.hyperflow.adapters.config;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 注册配置中心 Push 模式内核（纯 JDK）：按版本推送配置，支持原子生效与一键回滚。
 * 生产可对接 Nacos/Sentinel 规则持久化，配置订阅契约不变。
 */
public final class PushConfigCenter {
    private final Map<String, String> current = new HashMap<>();
    private final Map<Integer, Map<String, String>> snapshots = new HashMap<>();
    private int version = 0;

    public synchronized int push(Map<String, String> config) {
        Map<String, String> copy = config == null ? Map.of() : Map.copyOf(config);
        snapshots.put(++version, copy);
        current.clear();
        current.putAll(copy);
        return version;
    }

    public synchronized boolean rollbackTo(int targetVersion) {
        Map<String, String> snapshot = snapshots.get(targetVersion);
        if (snapshot == null) {
            return false;
        }
        current.clear();
        current.putAll(snapshot);
        version = targetVersion;
        return true;
    }

    public synchronized Optional<String> get(String key) {
        return Optional.ofNullable(current.get(key));
    }

    public synchronized int version() {
        return version;
    }
}
