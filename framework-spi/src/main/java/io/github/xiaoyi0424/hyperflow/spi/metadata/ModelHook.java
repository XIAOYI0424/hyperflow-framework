package io.github.xiaoyi0424.hyperflow.spi.metadata;

/**
 * 元数据编译/生效钩子 SPI。
 * 允许插件或业务在 ExecutionPlan 生成前后介入，是元模型能力上限的逃逸点之一。
 */
public interface ModelHook {
    String name();

    default void beforeCompile(String modelName) {
    }

    default void afterCompile(String modelName, Object executionPlan) {
    }
}
