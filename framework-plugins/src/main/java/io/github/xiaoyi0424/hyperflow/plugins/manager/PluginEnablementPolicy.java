package io.github.xiaoyi0424.hyperflow.plugins.manager;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 阶段 8 · 按租户/环境启用插件白名单。
 *
 * <p>默认 fail-closed：未显式启用的插件对某租户/环境不可见；
 * 支持全局启用（{@code *}）与租户级覆盖，延续许可白名单与隔离配额治理。
 */
public final class PluginEnablementPolicy {
    private final Map<String, Set<String>> tenantPlugins = new HashMap<>();
    private final Set<String> globallyEnabled = new HashSet<>();

    public void enableGlobally(String pluginName) {
        globallyEnabled.add(pluginName);
    }

    public void enableForTenant(String tenantId, String pluginName) {
        tenantPlugins.computeIfAbsent(tenantId, k -> new HashSet<>()).add(pluginName);
    }

    public boolean isEnabled(String pluginName, String tenantId) {
        return globallyEnabled.contains(pluginName)
                || tenantPlugins.getOrDefault(tenantId, Set.of()).contains(pluginName);
    }

    public void revoke(String pluginName) {
        globallyEnabled.remove(pluginName);
        tenantPlugins.values().forEach(set -> set.remove(pluginName));
    }
}
