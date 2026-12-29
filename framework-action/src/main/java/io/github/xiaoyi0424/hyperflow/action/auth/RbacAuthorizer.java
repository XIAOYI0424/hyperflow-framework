package io.github.xiaoyi0424.hyperflow.action.auth;

import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * RBAC 授权器：角色 → 权限映射，支持动作级权限校验。
 * 与认证（TokenVerifier）解耦，业务不感知鉴权细节。
 */
public final class RbacAuthorizer {
    private final Map<String, Set<String>> rolePermissions = new HashMap<>();

    public void grant(String role, String... permissions) {
        rolePermissions.computeIfAbsent(role, k -> new HashSet<>()).addAll(Set.of(permissions));
    }

    public boolean hasPermission(Identity identity, String permission) {
        if (identity == null) {
            return false;
        }
        if (identity.permissions().contains(permission)) {
            return true;
        }
        for (String role : identity.roles()) {
            if (rolePermissions.getOrDefault(role, Set.of()).contains(permission)) {
                return true;
            }
        }
        return false;
    }
}
