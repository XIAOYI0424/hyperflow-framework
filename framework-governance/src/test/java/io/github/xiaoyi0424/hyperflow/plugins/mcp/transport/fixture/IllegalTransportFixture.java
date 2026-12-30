package io.github.xiaoyi0424.hyperflow.plugins.mcp.transport.fixture;

import io.github.xiaoyi0424.hyperflow.plugins.mcp.tools.ModelListTool;

/**
 * 故意违规的夹具类：传输层直接依赖具体工具，绕过 McpServer 治理分发。
 * 仅用于 ArchitectureTest 负向验证，位于 test-classes 不会被生产类扫描导入。
 */
public final class IllegalTransportFixture {
    private final ModelListTool tool;

    public IllegalTransportFixture(ModelListTool tool) {
        this.tool = tool;
    }

    public ModelListTool tool() {
        return tool;
    }
}
