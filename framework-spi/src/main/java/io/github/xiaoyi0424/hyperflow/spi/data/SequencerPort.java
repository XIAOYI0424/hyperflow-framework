package io.github.xiaoyi0424.hyperflow.spi.data;

/**
 * 持久化序列端口：为业务主键提供<b>单调递增、重启不回退</b>的取号服务。
 * 业务代码不再自管 AtomicLong + 重启扫描 maxId（答题系统实测样板之一）。
 *
 * <p>宿主注入实现：文件存储场景使用 {@code FileSequencer}（持久化落盘），
 * 内存/测试场景使用 {@code InMemorySequencer}。
 */
public interface SequencerPort {

    /** 取下一个值：从 1 开始单调递增。 */
    long next(String name);

    /** 当前已发最大值（未发过返回 0）。 */
    long current(String name);
}
