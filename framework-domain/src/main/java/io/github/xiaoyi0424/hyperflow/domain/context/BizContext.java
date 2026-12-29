package io.github.xiaoyi0424.hyperflow.domain.context;

import java.util.Map;

/**
 * 业务上下文：携带租户、用户、链路标识，由框架运行时统一组装并传入业务函数。
 * 业务代码只读使用，不负责其生命周期。
 *
 * @param tenantId  租户 ID
 * @param userId    操作用户 ID
 * @param traceId   全链路追踪 ID
 * @param requestId 请求 ID（同时用于幂等）
 * @param attributes 扩展属性（只读视图）
 */
public record BizContext(
        String tenantId,
        String userId,
        String traceId,
        String requestId,
        Map<String, String> attributes) {

    public BizContext {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    public static BizContext of(String tenantId, String userId, String traceId, String requestId) {
        return new BizContext(tenantId, userId, traceId, requestId, Map.of());
    }

    public static BizContext anonymous() {
        return of("default", "anonymous", "", "");
    }
}
