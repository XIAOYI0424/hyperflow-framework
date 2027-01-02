package io.github.xiaoyi0424.hyperflow.adapters.auth;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.auth.TokenVerifier;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件多用户身份目录（补齐阶段 AL / AM）：以 JSON 文件声明「令牌 → 身份」映射，
 * 替代单静态令牌支撑多用户/多租户场景——每个用户可绑定独立令牌、租户、
 * 角色与数据/列级权限（{@code data:xxx} / {@code columns:xxx}）。
 *
 * <p>文件格式（UTF-8）：
 * <pre>{@code
 * {
 *   "users": [
 *     {"token": "tok-alice", "userId": "alice", "tenantId": "t1",
 *      "roles": ["admin"], "permissions": ["data:self", "columns:all"],
 *      "passwordHash": "pbkdf2-sha256:120000:...:..."},
 *     {"token": "tok-bob", "userId": "bob", "tenantId": "t1",
 *      "permissions": ["data:self"]}
 *   ]
 * }
 * }</pre>
 *
 * <p>fail-closed：空/未知令牌一律拒绝；令牌与口令均使用常量时间比较。
 * 口令哈希采用纯 JDK PBKDF2（见 {@link PasswordHasher}），
 * 仅声明 {@code passwordHash} 的用户可经 {@code POST /auth/login} 密码登录换取令牌。
 *
 * <p>热更新：{@code verify/authenticate/userSummaries} 读时检测文件 mtime，
 * 变化即自动重载——修改用户文件无需重启服务。
 * 接线：{@code HYPERFLOW_USERS_FILE} 环境变量指向该文件时自动启用，
 * 优先于 {@code HYPERFLOW_API_TOKEN} 单令牌基线。
 */
public final class FileUserDirectory implements TokenVerifier {
    private final Map<String, UserEntry> byToken = new ConcurrentHashMap<>();
    private final Map<String, UserEntry> byUserId = new ConcurrentHashMap<>();
    private final Path file;
    private volatile long loadedMtime;

    private record UserEntry(String token, Identity identity, String passwordHash) {
    }

    /** 从 JSON 用户文件加载；文件缺失或格式非法抛出 IllegalArgumentException。 */
    public static FileUserDirectory load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("User directory file not found: " + file);
        }
        FileUserDirectory directory = new FileUserDirectory(file);
        directory.reload();
        return directory;
    }

    /** 以内存映射构建（测试与编程装配用）；无文件则不参与热更新。 */
    public static FileUserDirectory of(Map<String, Identity> tokenToIdentity) {
        FileUserDirectory directory = new FileUserDirectory(null);
        for (Map.Entry<String, Identity> e : tokenToIdentity.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                throw new IllegalArgumentException("Token and identity must not be blank");
            }
            directory.register(new UserEntry(e.getKey(), e.getValue(), null));
        }
        directory.assertNonEmpty();
        return directory;
    }

    private FileUserDirectory(Path file) {
        this.file = file;
        this.loadedMtime = file == null ? 0L : mtime(file);
    }

    private void reload() {
        Map<String, UserEntry> tokens = new LinkedHashMap<>();
        Map<String, UserEntry> users = new LinkedHashMap<>();
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, Object> root = JsonCodec.parseObject(json);
            Object usersRaw = root.get("users");
            if (!(usersRaw instanceof List<?> list) || list.isEmpty()) {
                throw new IllegalArgumentException(
                        "User directory must declare non-empty \"users\" array");
            }
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("Each user must be a JSON object");
                }
                String token = text(map, "token");
                String userId = text(map, "userId");
                String tenantId = text(map, "tenantId");
                String passwordHash = map.get("passwordHash") == null
                        ? null : String.valueOf(map.get("passwordHash"));
                if (passwordHash != null && passwordHash.isBlank()) {
                    passwordHash = null;
                }
                Identity identity = new Identity(
                        userId, tenantId,
                        Set.copyOf(strings(map.get("roles"))),
                        Set.copyOf(strings(map.get("permissions"))));
                UserEntry entry = new UserEntry(token, identity, passwordHash);
                tokens.put(token, entry);
                users.put(userId, entry);
            }
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Failed to read user directory: " + file, e);
        }
        if (users.isEmpty()) {
            throw new IllegalArgumentException("User directory must contain at least one user");
        }
        synchronized (this) {
            byToken.clear();
            byToken.putAll(tokens);
            byUserId.clear();
            byUserId.putAll(users);
            loadedMtime = mtime(file);
        }
    }

    private void reloadIfNeeded() {
        if (file == null) {
            return;
        }
        long current = mtime(file);
        if (current != 0L && current != loadedMtime) {
            reload();
        }
    }

    private static long mtime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (java.io.IOException e) {
            return 0L;
        }
    }

    private void register(UserEntry entry) {
        byToken.put(entry.token(), entry);
        byUserId.put(entry.identity().userId(), entry);
    }

    private void assertNonEmpty() {
        if (byToken.isEmpty()) {
            throw new IllegalArgumentException("User directory must contain at least one user");
        }
    }

    @Override
    public Optional<Identity> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        reloadIfNeeded();
        for (Map.Entry<String, UserEntry> e : byToken.entrySet()) {
            if (MessageDigest.isEqual(
                    e.getKey().getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8))) {
                return Optional.of(e.getValue().identity());
            }
        }
        return Optional.empty();
    }

    /** 口令登录：仅对声明 passwordHash 的用户生效；用户名不存在或口令不符一律 empty（fail-closed）。 */
    public Optional<Identity> authenticate(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return Optional.empty();
        }
        reloadIfNeeded();
        UserEntry entry = byUserId.get(username);
        if (entry == null || entry.passwordHash() == null) {
            return Optional.empty();
        }
        if (!PasswordHasher.verify(password, entry.passwordHash())) {
            return Optional.empty();
        }
        return Optional.of(entry.identity());
    }

    /** 口令登录成功后取回该用户的 API 令牌（仅限配置了 passwordHash 的用户）。 */
    public Optional<String> tokenOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        reloadIfNeeded();
        UserEntry entry = byUserId.get(userId);
        if (entry == null || entry.passwordHash() == null) {
            return Optional.empty();
        }
        return Optional.of(entry.token());
    }

    /** 用户摘要（RBAC 控制台用）：不含令牌与口令哈希明文。 */
    public List<Map<String, Object>> userSummaries() {
        reloadIfNeeded();
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserEntry entry : byUserId.values()) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("userId", entry.identity().userId());
            summary.put("tenantId", entry.identity().tenantId());
            summary.put("roles", entry.identity().roles());
            summary.put("permissions", entry.identity().permissions());
            summary.put("passwordLogin", entry.passwordHash() != null);
            PasswordHasher.iterationsOf(entry.passwordHash()).ifPresent(i -> summary.put("pbkdf2Iterations", i));
            out.add(summary);
        }
        return out;
    }

    public int userCount() {
        reloadIfNeeded();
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
        List<String> out = new ArrayList<>();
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
