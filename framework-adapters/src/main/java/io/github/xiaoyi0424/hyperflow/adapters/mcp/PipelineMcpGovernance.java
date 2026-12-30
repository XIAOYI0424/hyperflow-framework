package io.github.xiaoyi0424.hyperflow.adapters.mcp;

import io.github.xiaoyi0424.hyperflow.action.auth.RbacAuthorizer;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.mcp.McpGovernance;
import io.github.xiaoyi0424.hyperflow.spi.observability.AuditSink;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxPort;
import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * MCP 治理边界的宿主实现：把 AI / MCP 调用强制接入已有底座。
 *
 * <p>RBAC 鉴权 → StabilityPipeline（超时/舱壁/限流/熔断/幂等/审计）→ Outbox 可靠留痕。
 * 生成物与工具无法绕过任何一项底座能力，业务代码同样零改动。
 */
public final class PipelineMcpGovernance implements McpGovernance {
    public static final String TOOL_PERMISSION_PREFIX = "mcp.";
    public static final String OUTBOX_TOPIC = "mcp.tool.executed";

    private final RbacAuthorizer rbac;
    private final StabilityPipeline pipeline;
    private final AuditSink auditSink;
    private final OutboxPort outbox;

    public PipelineMcpGovernance(RbacAuthorizer rbac, StabilityPipeline pipeline,
                                 AuditSink auditSink, OutboxPort outbox) {
        this.rbac = Objects.requireNonNull(rbac, "rbac");
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
        this.auditSink = Objects.requireNonNull(auditSink, "auditSink");
        this.outbox = Objects.requireNonNull(outbox, "outbox");
    }

    @Override
    public boolean authorize(Identity caller, String tool) {
        if (caller == null || tool == null || tool.isBlank()) {
            return false;
        }
        return rbac.hasPermission(caller, TOOL_PERMISSION_PREFIX + tool);
    }

    @Override
    public <C extends Command, R> R execute(String action, C command, BizContext context,
                                            BusinessHandler<C, R> handler) {
        Objects.requireNonNull(action, "action");
        // Outbox 与治理审计置于管道内部：幂等命中重放时不再重复发消息，审计阶段仍记录访问。
        return pipeline.execute(command, context, (cmd, ctx) -> {
            R result = handler.handle(cmd, ctx);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", action);
            payload.put("tenantId", ctx.tenantId());
            payload.put("userId", ctx.userId());
            payload.put("traceId", ctx.traceId());
            payload.put("requestId", ctx.requestId());
            outbox.append(new OutboxMessage(UUID.randomUUID().toString(), OUTBOX_TOPIC,
                    "McpToolExecuted", payload));
            audit(Map.of("kind", "MCP_EXECUTED", "action", action,
                    "tenantId", ctx.tenantId(), "userId", ctx.userId(),
                    "requestId", ctx.requestId()));
            return result;
        });
    }

    @Override
    public void audit(Map<String, Object> event) {
        auditSink.record(event);
    }
}
