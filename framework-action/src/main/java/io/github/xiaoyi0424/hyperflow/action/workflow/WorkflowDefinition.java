package io.github.xiaoyi0424.hyperflow.action.workflow;

import java.util.List;

/**
 * 工作流定义：节点按顺序流转，每个节点可指定审批模式（ANY=或签 / ALL=会签）与审批人集合。
 * 节点也可绑定 BusinessHandler 动作，实现「流程节点 → 业务动作」的解耦编排。
 */
public record WorkflowDefinition(
        String name,
        List<Node> nodes) {

    public WorkflowDefinition {
        if (name == null || nodes == null || nodes.isEmpty()) {
            throw new IllegalArgumentException("Workflow requires name and nodes");
        }
        nodes = List.copyOf(nodes);
    }

    public enum ApprovalMode {
        ANY, ALL
    }

    public record Node(String id, String name, ApprovalMode mode, List<String> assignees, String actionName) {
        public Node {
            assignees = assignees == null ? List.of() : List.copyOf(assignees);
        }

        public static Node approval(String id, String name, ApprovalMode mode, List<String> assignees) {
            return new Node(id, name, mode, assignees, null);
        }

        public static Node action(String id, String name, String actionName) {
            return new Node(id, name, ApprovalMode.ANY, List.of(), actionName);
        }
    }
}
