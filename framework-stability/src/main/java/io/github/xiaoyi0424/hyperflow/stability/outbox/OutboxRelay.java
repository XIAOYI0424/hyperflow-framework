package io.github.xiaoyi0424.hyperflow.stability.outbox;

import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;

import java.util.List;
import java.util.function.Consumer;

/**
 * 事务性发件箱中继：将已落库的 outbox 消息可靠投递到下游（MQ / 事件总线）。
 * 投递失败保留待投状态，恢复后自动重试，保证至少一次投递（消费端配合幂等）。
 */
public final class OutboxRelay {
    private final OutboxPort outbox;
    private final Consumer<OutboxMessage> publisher;
    private int maxAttemptsPerRun = 100;

    public OutboxRelay(OutboxPort outbox, Consumer<OutboxMessage> publisher) {
        this.outbox = outbox;
        this.publisher = publisher;
    }

    public int drainOnce() {
        List<OutboxMessage> pending = outbox.pending();
        int sent = 0;
        for (OutboxMessage message : pending) {
            if (sent >= maxAttemptsPerRun) {
                break;
            }
            try {
                publisher.accept(message);
                outbox.markSent(message.id());
                sent++;
            } catch (RuntimeException e) {
                // 保留待投状态，下次重投；不中断其余消息
            }
        }
        return sent;
    }

    /** 模拟 MQ 不可用时，drainOnce 不丢消息，恢复后补投。 */
    public void setMaxAttemptsPerRun(int maxAttemptsPerRun) {
        this.maxAttemptsPerRun = maxAttemptsPerRun;
    }
}
