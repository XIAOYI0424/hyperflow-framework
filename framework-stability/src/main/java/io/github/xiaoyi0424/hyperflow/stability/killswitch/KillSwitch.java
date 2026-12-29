package io.github.xiaoyi0424.hyperflow.stability.killswitch;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.spi.stability.PipelineNext;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * killSwitch：按动作一键熔断/降级，无需发版即可生效（策略热更新）。
 * 支持按租户精确关闭，或全局关闭某动作。
 */
public final class KillSwitch implements StabilityStage {
    private final Set<String> disabledActions = ConcurrentHashMap.newKeySet();
    private final Set<String> disabledTenantActions = ConcurrentHashMap.newKeySet();
    private final String actionName;
    private final int order;

    public KillSwitch(String actionName, int order) {
        this.actionName = actionName;
        this.order = order;
    }

    public void disable(String action) {
        disabledActions.add(action);
    }

    public void enable(String action) {
        disabledActions.remove(action);
    }

    public void disableForTenant(String action, String tenant) {
        disabledTenantActions.add(action + "@" + tenant);
    }

    public boolean isDisabled(String action, String tenant) {
        return disabledActions.contains(action) || disabledTenantActions.contains(action + "@" + tenant);
    }

    @Override
    public String name() {
        return "killSwitch";
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public <C, R> R execute(C command, BizContext context, PipelineNext<C, R> next) {
        if (isDisabled(actionName, context.tenantId())) {
            throw new BizException(StabilityErrorCode.KILL_SWITCH);
        }
        return next.proceed(command, context);
    }
}
