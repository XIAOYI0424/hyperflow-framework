package io.github.xiaoyi0424.hyperflow.adapters.id;

/**
 * Snowflake 分布式 ID 生成器（纯 JDK）：64 位 = 时间戳(41) + 数据中心(5) + 工作节点(5) + 序列号(12)。
 * 时钟回拨主动拒绝，避免产生重复 ID；单机毫秒内最多 4096 个 ID。
 */
public final class SnowflakeIdGenerator {
    private static final long EPOCH = 1_700_000_000_000L;
    private static final long SEQUENCE_BITS = 12L;
    private static final long WORKER_BITS = 5L;
    private static final long DC_BITS = 5L;
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    private static final long WORKER_SHIFT = SEQUENCE_BITS;
    private static final long DC_SHIFT = SEQUENCE_BITS + WORKER_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_BITS + DC_BITS;

    private final long workerId;
    private final long dataCenterId;
    private long lastTimestamp = -1L;
    private long sequence = 0L;

    public SnowflakeIdGenerator(long workerId, long dataCenterId) {
        if (workerId < 0 || workerId > 31 || dataCenterId < 0 || dataCenterId > 31) {
            throw new IllegalArgumentException("workerId/dataCenterId must be in [0,31]");
        }
        this.workerId = workerId;
        this.dataCenterId = dataCenterId;
    }

    public synchronized long nextId() {
        long now = System.currentTimeMillis();
        if (now < lastTimestamp) {
            throw new IllegalStateException("Clock moved backwards, reject ID generation");
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                now = waitNextMillis(lastTimestamp);
            }
        } else {
            sequence = 0;
        }
        lastTimestamp = now;
        return ((now - EPOCH) << TIMESTAMP_SHIFT)
                | (dataCenterId << DC_SHIFT)
                | (workerId << WORKER_SHIFT)
                | sequence;
    }

    private long waitNextMillis(long last) {
        long now = System.currentTimeMillis();
        while (now <= last) {
            now = System.currentTimeMillis();
        }
        return now;
    }
}
