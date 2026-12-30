package io.github.xiaoyi0424.hyperflow.plugins.fixture;

import io.github.xiaoyi0424.hyperflow.stability.pipeline.StabilityPipeline;

/**
 * 故意违规的夹具类：位于 plugins 包下却直接依赖 stability 具体实现，绕过 McpGovernance。
 * 仅用于 ArchitectureTest 负向验证，位于 test-classes 不会被生产类扫描导入。
 */
public final class IllegalPluginFixture {
    private final StabilityPipeline pipeline;

    public IllegalPluginFixture(StabilityPipeline pipeline) {
        this.pipeline = pipeline;
    }

    public StabilityPipeline pipeline() {
        return pipeline;
    }
}
