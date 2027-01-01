package io.github.xiaoyi0424.hyperflow.action.workflow;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.DomainEvent;
import io.github.xiaoyi0424.hyperflow.spi.eventbus.EventBus;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 轻量工作流引擎内核（纯 JDK）：支持顺序节点、或签(ANY)/会签(ALL)、
 * 待办/已办、节点绑定 BusinessHandler 动作、状态流转事件发布。
 * 生产级 BPMN 设计器可后续以 Flowable 适配器替换内核，业务契约不变。
 */
public final class WorkflowEngine {
    private final Map<String, WorkflowDefinition> definitions = new ConcurrentHashMap<>();
    private final Map<String, Instance> instances = new ConcurrentHashMap<>();
    private final Map<String, BusinessHandler<?, ?>> actions = new ConcurrentHashMap<>();
    private final EventBus eventBus;

    public WorkflowEngine(EventBus eventBus) {
        this.eventBus = eventBus;
    }

    public void registerDefinition(WorkflowDefinition definition) {
        definitions.put(definition.name(), definition);
    }

    public void registerAction(String actionName, BusinessHandler<?, ?> handler) {
        actions.put(actionName, handler);
    }

    public String start(String workflowName, BizContext ctx) {
        WorkflowDefinition def = definitions.get(workflowName);
        if (def == null) {
            throw new IllegalArgumentException("Unknown workflow: " + workflowName);
        }
        String id = UUID.randomUUID().toString();
        Instance instance = new Instance(id, workflowName, ctx.tenantId(), ctx.userId(), def.nodes().size());
        instances.put(id, instance);
        advance(instance, def, ctx);
        return id;
    }

    /** 审批：通过或驳回，驱动节点状态流转。 */
    public void approve(String instanceId, String userId, boolean pass, BizContext ctx) {
        Instance instance = instances.get(instanceId);
        if (instance == null) {
            throw new IllegalArgumentException("Unknown instance: " + instanceId);
        }
        if (instance.status != Status.RUNNING) {
            throw new IllegalStateException("Instance not running: " + instance.status);
        }
        WorkflowDefinition def = definitions.get(instance.workflowName);
        WorkflowDefinition.Node node = def.nodes().get(instance.currentNodeIndex);
        if (node.actionName() != null || !node.assignees().contains(userId)) {
            throw new IllegalArgumentException("User not assignee of current node: " + userId);
        }
        if (pass) {
            instance.approvedBy.add(userId);
            if (node.mode() == WorkflowDefinition.ApprovalMode.ALL
                    && !new HashSet<>(node.assignees()).equals(new HashSet<>(instance.approvedBy))) {
                return; // 会签尚差其他审批人
            }
            instance.completedNodes.add(instance.currentNodeIndex);
            instance.pendingTasks.remove(userId);
            instance.currentNodeIndex++;
            advance(instance, def, ctx);
        } else {
            instance.status = Status.REJECTED;
            emit(instance, "WorkflowRejected", userId);
        }
    }

    public Status status(String instanceId) {
        Instance instance = instances.get(instanceId);
        return instance == null ? null : instance.status;
    }

    public List<String> pendingTasks(String userId) {
        List<String> out = new ArrayList<>();
        for (Instance instance : instances.values()) {
            if (instance.status == Status.RUNNING && instance.pendingTasks.contains(userId)) {
                out.add(instance.id);
            }
        }
        return List.copyOf(out);
    }

    public List<String> completedHistory(String userId) {
        List<String> out = new ArrayList<>();
        for (Instance instance : instances.values()) {
            if (instance.initiator.equals(userId) || instance.approvedBy.contains(userId)) {
                out.add(instance.id);
            }
        }
        return List.copyOf(out);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void advance(Instance instance, WorkflowDefinition def, BizContext ctx) {
        while (instance.currentNodeIndex < def.nodes().size()) {
            WorkflowDefinition.Node node = def.nodes().get(instance.currentNodeIndex);
            if (node.actionName() != null) {
                BusinessHandler handler = actions.get(node.actionName());
                if (handler == null) {
                    throw new IllegalArgumentException("Unknown action: " + node.actionName());
                }
                handler.handle(new WorkflowActionCommand(instance.id, node.actionName()), ctx);
                instance.completedNodes.add(instance.currentNodeIndex);
                instance.currentNodeIndex++;
            } else {
                instance.approvedBy.clear();
                instance.pendingTasks.clear();
                instance.pendingTasks.addAll(node.assignees());
                emit(instance, "WorkflowTaskAssigned", node.id());
                return;
            }
        }
        instance.status = Status.COMPLETED;
        emit(instance, "WorkflowCompleted", null);
    }

    private void emit(Instance instance, String type, String ref) {
        if (eventBus != null) {
            eventBus.publish(new DomainEvent(UUID.randomUUID().toString(), type, instance.id,
                    Map.of("tenantId", instance.tenantId, "workflow", instance.workflowName, "ref",
                            ref == null ? "" : ref)));
        }
    }

    public enum Status {
        RUNNING, COMPLETED, REJECTED
    }

    private static final class Instance {
        final String id;
        final String workflowName;
        final String tenantId;
        final String initiator;
        int currentNodeIndex = 0;
        Status status = Status.RUNNING;
        final Set<Integer> completedNodes = new HashSet<>();
        final Set<String> approvedBy = new HashSet<>();
        final Set<String> pendingTasks = new HashSet<>();

        Instance(String id, String workflowName, String tenantId, String initiator, int nodeCount) {
            this.id = id;
            this.workflowName = workflowName;
            this.tenantId = tenantId;
            this.initiator = initiator;
        }
    }

    public record WorkflowActionCommand(String instanceId, String actionName)
            implements io.github.xiaoyi0424.hyperflow.domain.command.Command {
    }
}
