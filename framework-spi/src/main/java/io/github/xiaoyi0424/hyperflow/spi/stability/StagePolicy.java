package io.github.xiaoyi0424.hyperflow.spi.stability;

/**
 * 稳定性阶段策略：外部化配置（如 stability/&lt;action&gt;.yaml）映射到策略对象。
 * 支持开关、顺序、一键降级，策略变更无需改业务代码。
 */
public interface StagePolicy {
    boolean enabled();

    int order();

    /** 是否处于一键熔断/降级状态 */
    default boolean killSwitch() {
        return false;
    }
}
