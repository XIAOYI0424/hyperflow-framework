package io.github.xiaoyi0424.hyperflow.adapters.auth;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录限流器（补齐阶段 AT）：按用户名的失败窗口计数——窗口内失败达到阈值即锁定，
 * 防止对口令登录（{@code POST /auth/login}）的暴力破解。纯 JDK、零依赖；
 * 登录成功即清除该用户的失败计数。
 */
public final class LoginRateLimiter {
    private final int maxFailures;
    private final long windowMs;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    private record Window(long windowStart, int failures) {
    }

    /** 默认策略：15 分钟窗口内最多 5 次失败。 */
    public LoginRateLimiter() {
        this(5, 15 * 60_000L);
    }

    public LoginRateLimiter(int maxFailures, long windowMs) {
        if (maxFailures < 1 || windowMs <= 0) {
            throw new IllegalArgumentException("maxFailures must be >= 1 and windowMs must be > 0");
        }
        this.maxFailures = maxFailures;
        this.windowMs = windowMs;
    }

    /** 是否允许该用户名此刻尝试登录（窗口过期自动放行并清除计数）。 */
    public boolean tryAcquire(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        Window window = windows.get(username);
        if (window == null) {
            return true;
        }
        if (System.currentTimeMillis() - window.windowStart() >= windowMs) {
            windows.remove(username);
            return true;
        }
        return window.failures() < maxFailures;
    }

    public void recordFailure(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        windows.compute(username, (k, window) -> window == null || now - window.windowStart() >= windowMs
                ? new Window(now, 1)
                : new Window(window.windowStart(), window.failures() + 1));
    }

    public void recordSuccess(String username) {
        if (username != null) {
            windows.remove(username);
        }
    }

    /** 距离解锁剩余毫秒数（未锁定返回 0）。 */
    public long retryAfterMs(String username) {
        Window window = username == null ? null : windows.get(username);
        if (window == null) {
            return 0L;
        }
        long elapsed = System.currentTimeMillis() - window.windowStart();
        return Math.max(0L, windowMs - elapsed);
    }
}
