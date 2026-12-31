package io.github.xiaoyi0424.hyperflow.action.async;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.EventBus;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
import io.github.xiaoyi0424.hyperflow.stability.idempotency.IdempotencyStage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 J：受理/执行分离在 action 模块内的自测（覆盖率门禁校准）。 */
class AcceptExecuteDispatcherTest {

    static final class RecordingOutbox implements OutboxPort {
        private final Map<String, OutboxMessage> messages = new LinkedHashMap<>();

        @Override
        public void append(OutboxMessage message) {
            messages.put(message.id(), message);
        }

        @Override
        public List<OutboxMessage> pending() {
            return new ArrayList<>(messages.values());
        }

        @Override
        public void markSent(String id) {
            messages.remove(id);
        }
    }

    static final class RecordingBus implements EventBus {
        final List<DomainEvent> published = new ArrayList<>();

        @Override
        public void publish(DomainEvent event) {
            published.add(event);
        }

        @Override
        public void subscribe(String eventType, Consumer<DomainEvent> handler) {
            // 测试不需要订阅
        }

        @Override
        public int deadLetterCount() {
            return 0;
        }
    }

    record Cmd(long id) implements Command {
    }

    @Test
    void acceptWritesReceiptAndOutboxThenExecuteRunsIndependently() {
        RecordingOutbox outbox = new RecordingOutbox();
        RecordingBus bus = new RecordingBus();
        AcceptExecuteDispatcher dispatcher = new AcceptExecuteDispatcher(
                List.of(IdempotencyStage.byRequestId(1)), List.of(), outbox, bus);
        BizContext ctx = BizContext.of("t1", "alice", "tr", "req-1");

        String receipt = dispatcher.accept("order.create", new Cmd(1), ctx, (c, x) -> "accepted");
        assertEquals("ACCEPTED", dispatcher.receiptStatus(receipt));
        assertEquals(1, outbox.pending().size());
        assertEquals("order.create.execute", outbox.pending().get(0).topic());

        // 重复受理（幂等）：不重复写 Outbox
        dispatcher.accept("order.create", new Cmd(1), ctx, (c, x) -> "accepted");
        assertEquals(1, outbox.pending().size());

        // 执行端独立管道
        assertEquals("executed", dispatcher.execute("order.create", new Cmd(1), ctx, (c, x) -> "executed"));
    }

    @Test
    void acceptWithoutRequestIdGeneratesReceipt() {
        RecordingOutbox outbox = new RecordingOutbox();
        AcceptExecuteDispatcher dispatcher = new AcceptExecuteDispatcher(
                List.of(), List.of(), outbox, new RecordingBus());
        BizContext ctx = BizContext.of("t1", "alice", "tr", "");
        String receipt = dispatcher.accept("order.create", new Cmd(2), ctx, (c, x) -> "ok");
        assertFalse(receipt.isBlank());
        assertEquals("ACCEPTED", dispatcher.receiptStatus(receipt));
    }
}
