package io.github.xiaoyi0424.hyperflow.action.workflow;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowEngineTest {

    @Test
    void anyApprovalFlowWithActionNode() {
        List<String> events = new ArrayList<>();
        WorkflowEngine engine = new WorkflowEngine(new RecordingEventBus(events));
        AtomicInteger actionRuns = new AtomicInteger();
        engine.registerAction("notify", (cmd, ctx) -> actionRuns.incrementAndGet());
        engine.registerDefinition(new WorkflowDefinition("leave", List.of(
                WorkflowDefinition.Node.approval("n1", "主管审批",
                        WorkflowDefinition.ApprovalMode.ANY, List.of("mgr1", "mgr2")),
                WorkflowDefinition.Node.action("n2", "通知", "notify"))));

        BizContext ctx = BizContext.of("t1", "alice", "", "r1");
        String id = engine.start("leave", ctx);
        assertEquals(WorkflowEngine.Status.RUNNING, engine.status(id));
        assertTrue(engine.pendingTasks("mgr1").contains(id));
        assertTrue(engine.pendingTasks("mgr2").contains(id));

        engine.approve(id, "mgr1", true, ctx); // 或签：任一人通过即流转
        assertEquals(WorkflowEngine.Status.COMPLETED, engine.status(id));
        assertEquals(1, actionRuns.get(), "动作节点执行");
        assertTrue(events.contains("WorkflowCompleted"));
    }

    @Test
    void allApprovalRequiresEveryAssignee() {
        WorkflowEngine engine = new WorkflowEngine(null);
        engine.registerDefinition(new WorkflowDefinition("purchase", List.of(
                WorkflowDefinition.Node.approval("n1", "会签",
                        WorkflowDefinition.ApprovalMode.ALL, List.of("a", "b")))));
        BizContext ctx = BizContext.of("t1", "alice", "", "r2");
        String id = engine.start("purchase", ctx);

        engine.approve(id, "a", true, ctx);
        assertEquals(WorkflowEngine.Status.RUNNING, engine.status(id), "会签尚差 b");
        engine.approve(id, "b", true, ctx);
        assertEquals(WorkflowEngine.Status.COMPLETED, engine.status(id));
    }

    @Test
    void rejectionAndUnauthorizedApprove() {
        WorkflowEngine engine = new WorkflowEngine(null);
        engine.registerDefinition(new WorkflowDefinition("leave", List.of(
                WorkflowDefinition.Node.approval("n1", "主管",
                        WorkflowDefinition.ApprovalMode.ANY, List.of("mgr")))));
        BizContext ctx = BizContext.of("t1", "alice", "", "r3");
        String id = engine.start("leave", ctx);
        assertThrows(IllegalArgumentException.class, () -> engine.approve(id, "stranger", true, ctx));
        engine.approve(id, "mgr", false, ctx);
        assertEquals(WorkflowEngine.Status.REJECTED, engine.status(id));
    }

    @Test
    void unknownWorkflowAndDoubleApproveRejected() {
        WorkflowEngine engine = new WorkflowEngine(null);
        engine.registerDefinition(new WorkflowDefinition("leave", List.of(
                WorkflowDefinition.Node.approval("n1", "主管",
                        WorkflowDefinition.ApprovalMode.ANY, List.of("mgr")))));
        BizContext ctx = BizContext.of("t1", "alice", "", "r4");
        assertThrows(IllegalArgumentException.class, () -> engine.start("missing", ctx));
        String id = engine.start("leave", ctx);
        engine.approve(id, "mgr", true, ctx);
        assertEquals(WorkflowEngine.Status.COMPLETED, engine.status(id));
        assertThrows(IllegalStateException.class, () -> engine.approve(id, "mgr", true, ctx),
                "已结束实例不可重复审批");
        assertTrue(engine.completedHistory("mgr").contains(id));
        assertNull(engine.status("unknown"));
    }

    @Test
    void allApprovalRejectionEndsImmediately() {
        WorkflowEngine engine = new WorkflowEngine(null);
        engine.registerDefinition(new WorkflowDefinition("purchase", List.of(
                WorkflowDefinition.Node.approval("n1", "会签",
                        WorkflowDefinition.ApprovalMode.ALL, List.of("a", "b")))));
        BizContext ctx = BizContext.of("t1", "alice", "", "r5");
        String id = engine.start("purchase", ctx);
        engine.approve(id, "a", false, ctx);
        assertEquals(WorkflowEngine.Status.REJECTED, engine.status(id));
    }

    private static final class RecordingEventBus implements io.github.xiaoyi0424.hyperflow.spi.eventbus.EventBus {
        private final List<String> events;

        RecordingEventBus(List<String> events) {
            this.events = events;
        }

        @Override
        public void publish(DomainEvent event) {
            events.add(event.type());
        }

        @Override
        public void subscribe(String eventType, java.util.function.Consumer<DomainEvent> handler) {
        }

        @Override
        public int deadLetterCount() {
            return 0;
        }
    }
}
