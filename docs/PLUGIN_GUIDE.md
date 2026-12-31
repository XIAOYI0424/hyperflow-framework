# 插件开发指南（SPI 契约与版本治理）

HyperFlow 的内置与三方插件实现同一 `Plugin` SPI，平权扩展。本指南覆盖阶段 6.3 落地的 `PluginDescriptor` + `PluginRegistry` 治理机制。

## 1. 扩展点速查

| SPI | 包路径 | 用途 |
|---|---|---|
| `Plugin` | `spi.plugin` | 生命周期 `init → start → stop` |
| `McpTool` | `spi.mcp` | 向 MCP Server 注册受治理工具（权限 `mcp.<name>`） |
| `McpTransport` / `McpTransportGuard` | `spi.mcp` | 传输层接入与稳定性守护 |
| `AiModel` | `spi.ai` | 真实 LLM 或离线确定性模型适配 |
| `ModelHook` | `spi.metadata` | 元数据编译前后钩子 |
| `PermissionProvider` / `TokenVerifier` / `AuditSink` | `spi.*` | 宿主权限、认证与审计端口 |

依赖铁律（ArchUnit 在 CI 强制）：`framework-plugins` 只允许依赖 `domain` / `spi` / `metadata`，**禁止**直连 `adapters` / `stability` / `action`；MCP 工具与 AI 生成物必须经 `McpGovernance` 进入宿主底座。

## 2. 插件描述符与许可白名单

```java
PluginDescriptor descriptor = PluginDescriptor.of(
        "plugin-ai-mcp", "2.0.0", "Apache-2.0",
        Set.of("spi.mcp.tool:1"),
        Set.of("spi.plugin:1", "spi.mcp:1", "spi.ai:1"));
```

- **版本**：语义化版本 `major.minor.patch`。
- **许可白名单**：`MIT` / `Apache-2.0` / `BSD-3-Clause`；`AGPL-3.0` / `BSL` / `SUL` 一律拒绝注册。
- **SPI 契约版本**：格式 `spiName:major`，主版本变化视为不兼容；宿主能力由 `PluginRegistry` 构造参数注入，插件不得自报宿主能力。
- **名称一致性**：`descriptor.name()` 必须与 `Plugin.name()` 相同，重复注册拒绝。

## 3. 注册与生命周期

```java
PluginRegistry registry = new PluginRegistry(new PluginManager(),
        Set.of("spi.plugin:1", "spi.mcp:1", "spi.ai:1", "spi.metadata:1"));
registry.register(server, Map.of("mode", "strict"), descriptor);
registry.manager().startAll();
```

校验失败不留下半注册状态：`PluginManager` 仅在描述符、许可、SPI 契约版本全部通过后执行 `register`。

## 4. 开发自定义 MCP 工具

```java
public final class MyTool implements McpTool {
    public String name() { return "order.summary"; }
    public String description() { return "Aggregate order summary"; }
    public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
    public McpResult call(McpRequest request) {
        // 仅通过 request.context() 与 SPI 端口访问数据，不自行鉴权或直连存储
        return McpResult.ok(Map.of("tenant", request.context().tenantId()));
    }
}
server.register(new MyTool());
// 宿主 RBAC 授予：rbac.grant("role", "mcp.order.summary");
```

工具无需手写权限判断，但必须假定运行时仅能拿到调用者自身权限范围内的数据。

## 5. 接入真实 LLM

实现 `AiModel.generate(prompt)` 替换 `RuleBasedAiModel`（生产可用 `LlmAiModelAdapter`）：带超时预算、提示词与输出配额、失败降级；模型输出一律不可信，必须经 `ModelValidator`、import 白名单与人工 review 才能生效。

## 6. 类加载隔离与资源配额（阶段 7）

- `IsolatedPluginClassLoader`：JDK / `domain..` / `spi..` / `metadata..` 契约类一律父优先，保证插件与宿主共享同一 SPI 类型身份；插件自有类按独立 URL 隔离，避免同名类冲突。
- `PluginIsolationManager`：按插件名创建与关闭隔离加载器，防止类加载器泄漏。
- `PluginQuota`（默认 64 插件 / 64 KiB 隔离配置 / 单插件 4096 类）：`PluginRegistry` 强制插件数量与配置字节上限，类加载器强制类数量上限；越界即 fail-closed。

```java
PluginRegistry registry = new PluginRegistry(new PluginManager(), hostSpis, PluginQuota.defaults());
PluginIsolationManager isolation = new PluginIsolationManager(PluginQuota.defaults(), getClass().getClassLoader());
IsolatedPluginClassLoader loader = isolation.create("plugin-ai-mcp", pluginUrls);
```

## 7. 插件分发与安全（阶段 8）

- `PluginSignatureVerifier`：按 `PluginDescriptor.sha256` 校验产物 SHA-256 摘要（含签名密钥），支持 `putKey` / `rotateTo` 密钥轮换，轮换并行期内新旧密钥均可校验；描述符无摘要或摘要不匹配即 fail-closed。
- `PluginEnablementPolicy`：按租户/环境启用插件白名单，默认 fail-closed；`enableGlobally` 全局启用、`enableForTenant` 租户级启用、`revoke` 一键撤销。

```java
PluginSignatureVerifier verifier = new PluginSignatureVerifier();
verifier.putKey("k1", "secret-v1");
verifier.putKey("k2", "secret-v2");
verifier.rotateTo("k2");
boolean trusted = verifier.verify(artifactBytes, descriptor);

PluginEnablementPolicy enablement = new PluginEnablementPolicy();
enablement.enableForTenant("t1", "plugin-ai-mcp");
boolean allowed = enablement.isEnabled("plugin-ai-mcp", "t1");
```

## 8. 升级与兼容策略

- 内核 API 破坏性变更 → 升主版本；新增 SPI / 非破坏性能力 → 升次版本；修复 → 升修订号。
- 变更记录见 [`CHANGELOG.md`](../CHANGELOG.md)，阶段 6 设计见 `逻辑文档/20261230_阶段6_生产生态适配与插件市场设计.md`。
