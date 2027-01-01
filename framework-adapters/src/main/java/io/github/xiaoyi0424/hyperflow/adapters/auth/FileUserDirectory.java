package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件多用户身份目录（补齐阶段 AL）：以 JSON 文件声明「令牌 → 身份」映射，
 * 替代单静态令牌支撑多用户/多租户场景——每个用户可绑定独立令牌、租户、
 * 角色与数据/列级权限（{@code data:xxx} / {@code columns:xxx}）。
 *
 * <p>文件格式（UTF-8）：
 * <pre>{@code
 * {
 *   "users": [
 *     {"token": "tok-alice", "userId": "alice", "tenantId": "t1",
 *      "roles": ["admin"], "permissions": ["data:self", "columns:all"]},
 *     {"token": "tok-bob", "userId": "bob", "tenantId": "t1",
 *      "permissions": ["data:self"]}
 *   ]
 * }
 * }</pre>
 *
 * <p>fail-closed：空/未知令牌一律拒绝；令牌比较使用常量时间比较。
 * 接线：{@code HYPERFLOW_USERS_FILE} 环境变量指向该文件时自动启用，
 * 优先于 {@code HYPERFLOW_API_TOKEN} 单令牌基线。
 */
public final class FileUserDirectory implements TokenVerifier {
    private final Map<String, Identity> byToken = new ConcurrentHashMap<>();

    /** 从 JSON 用户文件加载；文件缺失或格式非法抛出 IllegalArgumentException。 */
    public static FileUserDirectory load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("User directory file not found: " + file);
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, Object> root = JsonCodec.parseObject(json);
            Object usersRaw = root.get("users");
            if (!(usersRaw instanceof List<?> users) || users.isEmpty()) {
                throw new IllegalArgumentException("User directory must declare non-empty \"users\" array");
            }
            FileUserDirectory directory = new FileUserDirectory();
            for (Object item : users) {
                if (!(item instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("Each user must be a JSON object");
                }
                String token = text(map, "token");
                String userId = text(map, "userId");
                String tenantId = text(map, "tenantId");
                directory.byToken.put(token, new Identity(
                        userId, tenantId,
                        Set.copyOf(strings(map.get("roles"))),
                        Set.copyOf(strings(map.get("permissions")))));
            }
            return directory;
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Failed to read user directory: " + file, e);
        }
    }

    /** 以内存映射构建（测试与编程装配用）。 */
    public static FileUserDirectory of(Map<String, Identity> tokenToIdentity) {
        FileUserDirectory directory = new FileUserDirectory();
        for (Map.Entry<String, Identity> e : tokenToIdentity.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                throw new IllegalArgumentException("Token and identity must not be blank");
            }
            directory.byToken.put(e.getKey(), e.getValue());
        }
        if (directory.byToken.isEmpty()) {
            throw new IllegalArgumentException("User directory must contain at least one user");
        }
        return directory;
    }

    private FileUserDirectory() {
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<String, Identity> e : byToken.entrySet()) {
            if (MessageDigest.isEqual(
                    e.getKey().getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8))) {
                return Optional.of(e.getValue());
            }
        }
        return Optional.empty();
    }

    public int userCount() {
        return byToken.size();
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException("User entry missing field: " + key);
        }
        return String.valueOf(value);
    }

    private static List<String> strings(Object raw) {
        List<String> out = new java.util.ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item));
                }
            }
        }
        return out;
    }
}
