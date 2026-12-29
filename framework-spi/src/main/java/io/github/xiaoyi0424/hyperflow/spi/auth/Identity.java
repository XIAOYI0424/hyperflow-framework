package io.github.xiaoyi0424.hyperflow.spi.auth;

import java.util.Set;

/**
 * 认证身份：由认证适配器从 JWT/OAuth2 解析，注入 BizContext 供授权使用。
 */
public record Identity(String userId, String tenantId, Set<String> roles, Set<String> permissions) {
    public Identity {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }
}
