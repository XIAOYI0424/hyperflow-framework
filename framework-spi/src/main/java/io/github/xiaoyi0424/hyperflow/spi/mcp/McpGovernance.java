package io.github.xiaoyi0424.hyperflow.spi.mcp;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;

import java.util.Map;

/**
 * AI / MCP 治理边界 SPI：底座始终掌握权限、审计、Outbox 与稳定性管道。
 *
 * <p>所有 MCP 工具调用与 AI 生成物的生效动作必须经此接口进入宿主底座，
 * 由宿主实现（Adapters 层）装配 RBAC + StabilityPipeline + AuditSink + OutboxPort。
 * 插件与生成代码只依赖此 SPI，无法直接访问具体基础设施。
 */
public interface McpGovernance {

    /** 按调用者自身权限判定工具可用性；身份缺失或未知权限一律拒绝（fail-closed）。 */
    boolean authorize(Identity caller, String tool);

    /** 经同一稳定性管道执行动作，并保证审计与 Outbox 留痕。 */
    <C extends Command, R> R execute(String action, C command, BizContext context,
                                     BusinessHandler<C, R> handler);

    /** 记录治理事件（如人工审批、越权拒绝），与业务审计共用同一 AuditSink。 */
    void audit(Map<String, Object> event);
}
