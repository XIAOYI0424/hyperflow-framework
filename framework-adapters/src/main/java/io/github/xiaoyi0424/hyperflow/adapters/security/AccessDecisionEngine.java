package io.github.xiaoyi0424.hyperflow.adapters.security;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 阶段 14 · 访问决策引擎：基于主体/角色/资源/动作/环境的策略判定，
 * 默认拒绝（fail-closed），显式拒绝优先于允许，确保身份由宿主认证层注入后统一鉴权。
 */
public final class AccessDecisionEngine {
    public record Request(String subject, Set<String> roles, String resource, String action, String environment) {
        public Request {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }
    }

    public enum Effect {
        ALLOW, DENY
    }

    public record Policy(Effect effect, String role, String resource, String action, String environment) {
    }

    private final List<Policy> policies = new ArrayList<>();

    public void allow(String role, String resource, String action, String environment) {
        policies.add(new Policy(Effect.ALLOW, role, resource, action, environment));
    }

    public void deny(String role, String resource, String action, String environment) {
        policies.add(new Policy(Effect.DENY, role, resource, action, environment));
    }

    /** 决策：任一 DENY 命中即拒绝；否则任一 ALLOW 命中才允许；无命中默认拒绝。 */
    public boolean decide(Request request) {
        boolean allowed = false;
        for (Policy p : policies) {
            if (!matches(p, request)) {
                continue;
            }
            if (p.effect() == Effect.DENY) {
                return false;
            }
            allowed = true;
        }
        return allowed;
    }

    private boolean matches(Policy p, Request r) {
        boolean roleMatch = "*".equals(p.role()) || r.roles().contains(p.role());
        boolean envMatch = "*".equals(p.environment()) || p.environment().equals(r.environment());
        return roleMatch && envMatch
                && p.resource().equals(r.resource())
                && p.action().equals(r.action());
    }

    public int policyCount() {
        return policies.size();
    }
}
