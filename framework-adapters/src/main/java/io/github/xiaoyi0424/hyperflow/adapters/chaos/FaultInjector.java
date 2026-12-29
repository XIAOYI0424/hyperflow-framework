package io.github.xiaoyi0424.hyperflow.adapters.chaos;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 故障注入器：在测试中模拟基础设施故障（Redis 宕机、MQ 不可用、下游超时、DB 慢查询等），
 * 用于验证降级/隔离行为，且不修改任何业务代码。
 */
public final class FaultInjector {
    private final ConcurrentHashMap<String, Boolean> flags = new ConcurrentHashMap<>();

    public void inject(String fault) {
        flags.put(fault, true);
    }

    public void recover(String fault) {
        flags.remove(fault);
    }

    public boolean active(String fault) {
        return Boolean.TRUE.equals(flags.get(fault));
    }

    public void recoverAll() {
        flags.clear();
    }

    /** 若故障激活则在入口抛出，模拟组件不可用。 */
    public void check(String fault) {
        if (active(fault)) {
            throw new IllegalStateException("Injected fault: " + fault);
        }
    }

    public static final String REDIS_DOWN = "redis.down";
    public static final String MQ_DOWN = "mq.down";
    public static final String DOWNSTREAM_TIMEOUT = "downstream.timeout";
    public static final String DB_SLOW = "db.slow";
    public static final String METADATA_DOWN = "metadata.down";
    public static final String TENANT_SPIKE = "tenant.spike";
    public static final String MODULE_RELEASE = "module.release";

    public <T> T guard(String fault, Supplier<T> action) {
        check(fault);
        return action.get();
    }
}
