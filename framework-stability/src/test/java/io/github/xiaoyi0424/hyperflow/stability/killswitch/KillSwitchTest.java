package io.github.xiaoyi0424.hyperflow.stability.killswitch;

import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.stability.StabilityErrorCode;
import io.github.xiaoyi0424.hyperflow.stability.policy.StabilityPolicyRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KillSwitchTest {

    @Test
    void disablesActionGloballyAndPerTenantWithoutRedeploy() {
        KillSwitch sw = new KillSwitch("order.create", 1);
        BizContext t1 = BizContext.of("t1", "u", "", "");
        BizContext t2 = BizContext.of("t2", "u", "", "");

        assertEquals("ok", sw.execute(new Cmd(), t1, (c, x) -> "ok"));
        sw.disableForTenant("order.create", "t1");
        BizException ex = assertThrows(BizException.class,
                () -> sw.execute(new Cmd(), t1, (c, x) -> "ok"));
        assertEquals(StabilityErrorCode.KILL_SWITCH.code(), ex.errorCode().code());
        assertEquals("ok", sw.execute(new Cmd(), t2, (c, x) -> "ok"), "其他租户不受影响");

        sw.disable("order.create");
        assertThrows(BizException.class, () -> sw.execute(new Cmd(), t2, (c, x) -> "ok"));
        sw.enable("order.create");
        sw.disableForTenant("order.create", "t1"); // 仅 t1 仍禁用
        assertEquals("ok", sw.execute(new Cmd(), t2, (c, x) -> "ok"));
    }

    @Test
    void policyRepositorySupportsHotUpdate() {
        StabilityPolicyRepository repo = new StabilityPolicyRepository();
        repo.loadFromClasspath("order.create", "stability/order.create.properties");
        assertEquals(800.0, repo.doubleValue("order.create", "timeout.budgetMs", 0));
        assertEquals(5000.0, repo.doubleValue("order.create", "rateLimit.qps", 0));
        assertFalse(repo.enabled("order.create", "killSwitch", true));
        repo.set("order.create", "rateLimit.qps", "5000");
        assertEquals(5000.0, repo.doubleValue("order.create", "rateLimit.qps", 0));
        repo.set("order.create", "rateLimit.qps", "1000");
        assertEquals(1000.0, repo.doubleValue("order.create", "rateLimit.qps", 0));
        assertFalse(repo.enabled("order.create", "killSwitch", false));
    }

    private record Cmd() implements Command {
    }
}
