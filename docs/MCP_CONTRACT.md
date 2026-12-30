# MCP 契约与 AI/MCP 治理边界

阶段 5 交付 `plugin-ai-mcp`：以纯 JDK 实现 MCP（Model Context Protocol）JSON-RPC 2.0 子集，把框架能力暴露给 AI Agent，但**底座始终掌握治理能力**。

## 1. 协议契约

传输层由宿主决定（HTTP / stdio / 进程内调用）；协议层统一为 JSON-RPC 2.0：

| 方法 | 入参 | 返回 |
|---|---|---|
| `initialize` | `{}` | `protocolVersion: 2024-11-05`、`capabilities.tools`、`serverInfo{name: plugin-ai-mcp, version: 2.0.0}` |
| `ping` | `{}` | `{}` |
| `tools/list` | `{}` | `tools[]`，**仅包含调用者有权使用的工具** |
| `tools/call` | `{name, arguments}` | `{content: [{type:"text", text}], isError, structuredContent?}` |

错误码：JSON-RPC `-32700` 解析错误、`-32601` 未知方法；工具级错误以 `isError: true` 返回，业务错误码见 `AiErrorCode`：`MCP.FORBIDDEN`、`MCP.UNKNOWN_TOOL`、`MCP.INVALID_ARGUMENT`、`AI.DRAFT_NOT_APPROVED`、`AI.SELF_APPROVAL_FORBIDDEN`。

**身份来源铁律**：`McpServer.handle(jsonRpc, Identity, BizContext)` 的调用者身份与业务上下文必须由宿主认证层（JWT/TokenVerifier）注入，禁止从 MCP 客户端参数自报，否则 Agent 可伪造权限。

## 2. 内置工具与权限

权限命名统一为 `mcp.<工具名>`，由 `RbacAuthorizer` 判定；身份缺失、未知权限一律 fail-closed。

| 工具 | 所需权限 | 能力 | 治理约束 |
|---|---|---|---|
| `model.list` | `mcp.model.list` | 列出本地 `ExecutionPlan` | 只读 Fail-static 本地缓存 |
| `model.get` | `mcp.model.get` | 查看字段/敏感标记/DDL | 只读 |
| `record.query` | `mcp.record.query` | 按模型查询记录 | 经 `RecordQueryPort` → `CrudEngine`，强制租户/行级/列级权限 |
| `policy.get` | `mcp.policy.get` | 查看动作策略快照 | 只读 |
| `policy.suggest` | `mcp.policy.suggest` | 按 QPS/写放大/SLO 推导限流、舱壁、超时建议 | 只读，不直接生效 |
| `policy.set` | `mcp.policy.set` | 热更新白名单策略键 | 仅接受 8 个白名单键与正有限数值 |
| `ai.draft` | `mcp.ai.draft` | 需求 → 元数据 + Handler 骨架 + 策略建议 | 生成物固定 `PENDING_REVIEW` |
| `ai.review` | `mcp.ai.review` | 审批/驳回草案 | **禁止自审**（审批人 ≠ 提交者），全程审计 |
| `model.compile` | `mcp.model.compile` | 编译**已审批**草案为 `ExecutionPlan` | 未审批直接拒绝，且校验生成物 import 白名单 |

## 3. 一次受治理的 MCP 调用链路

```text
Host Auth (JWT/TokenVerifier)
  → McpServer.handle(jsonRpc, Identity, BizContext)
  → McpGovernance.authorize(identity, "mcp." + tool)      [RBAC fail-closed]
  → McpGovernance.execute(tool, McpToolCommand, ctx, tool::call)
      → StabilityPipeline                                 [超时/舱壁/限流/幂等/审计]
      → Tool.call(McpRequest)                             [经 SPI 访问元数据/策略/数据]
      → OutboxPort.append(McpToolExecuted)                [幂等重放不重复投递]
      → AuditSink.record(MCP_EXECUTED)
```

`McpGovernance` 位于 `framework-spi`，宿主实现 `PipelineMcpGovernance` 位于 `framework-adapters`。插件侧（`framework-plugins`）只依赖 SPI / Domain / Metadata，ArchUnit 红线 `aiMcpPluginsMustNotBypassGovernance` 在 CI 中禁止插件直连 `adapters` / `stability` / `action`，并附负向测试证明红线有效。

## 4. AI 辅助交付流水线

1. **需求解析**：`AiModel.generate(prompt)`（SPI）。默认提供纯 JDK 的 `RuleBasedAiModel`，可替换为 OpenAI / Ollama / 内部模型实现，输出一律视为不可信草案。
2. **元数据与骨架**：`AiDraftService` 解析为 `Requirement` → `ModelDef` → `ExecutionPlan`（`ModelValidator` 强制校验）→ `HandlerSkeletonGenerator` 生成 `BusinessHandler` 骨架；生成物只允许 import `java..` / `domain..` / `spi..`，禁止框架注解与基础设施依赖，租户 ID 由 `BizContext` 注入而非命令自报。
3. **策略建议**：`PolicyAdvisor` 按 Little's Law 与容量模型推导限流阈值（QPS × 1.5）、舱壁容量（QPS × P99秒 × 2）、超时预算（SLO P99 × 0.8）及所需 DB QPS。
4. **人工 review 门禁**：`ai.review` 要求审批人与提交者不同；`model.compile` 仅接受 `APPROVED` 草案。生成与审批事件均写入 `AuditSink`。

## 5. HTTP / SSE 传输（阶段 6.1）

`McpHttpTransport` 实现 `McpTransport` SPI，基于 JDK HttpServer 暴露：

| 端点 | 方法 | 说明 |
|---|---|---|
| `/mcp` | POST | JSON-RPC 2.0 请求体，需 `Authorization: Bearer <token>` |
| `/mcp/health` | GET | 健康检查，返回 `status: UP` 与插件版本 |

- **身份**：`BearerTokenIdentityResolver` 委托 `TokenVerifier`（如 `JwtTokenService` / OAuth2/JWKS 适配器）解析 `Identity`；缺失或失效返回 401（`-32001`）并写 `MCP_TRANSPORT_UNAUTHORIZED` 审计。客户端自报 `X-Data-Perm` / `X-Column-Perm` 等权限头被忽略，数据权限由宿主 `PermissionProvider` 基于身份注入。
- **有界请求**：默认请求体上限 64 KiB，超限返回 413（`-32002`）；传输请求经 `McpTransportGuard` → `PipelineMcpTransportGuard` 进入同一 `StabilityPipeline`（超时/舱壁/限流/审计）。
- **幂等键隔离**：传输层与工具层可能共用同一管道，`PipelineMcpTransportGuard` 为传输请求使用 `transport:<requestId>` 命名空间，避免与工具级 `McpResult` 去重冲突。
- **错误映射**：`STABILITY.TIMEOUT` → 504、`BULKHEAD_FULL`/`RATE_LIMITED` → 429、未捕获异常 → 500（`-32603`），均返回 JSON-RPC 错误信封。

## 6. 装配示例

```java
RbacAuthorizer rbac = new RbacAuthorizer();
rbac.grant("admin", "mcp.model.list", "mcp.model.get", "mcp.record.query",
        "mcp.policy.get", "mcp.policy.set", "mcp.policy.suggest",
        "mcp.ai.draft", "mcp.ai.review", "mcp.model.compile");
StabilityPipeline pipeline = new StabilityPipeline(List.of(
        new TimeoutStage(200, TimeUnit.MILLISECONDS, 1),
        BulkheadStage.perTenant(new BulkheadRegistry(16), 50, 2),
        new RateLimitStage(1000, 3, 30_000, 3),
        IdempotencyStage.byRequestId(4),
        new AuditStage("mcp", auditSink, 5)));
McpGovernance governance = new PipelineMcpGovernance(rbac, pipeline, auditSink, outbox);
McpServer server = McpServer.builtin(governance, planStore, policies,
        new CrudRecordQueryAdapter(planStore, crudEngine), llmAiModelAdapter);
McpHttpTransport transport = new McpHttpTransport(server,
        new BearerTokenIdentityResolver(new HeaderTokenVerifier(jwt)),
        new PipelineMcpTransportGuard(pipeline), governance);
transport.start(8080);
String response = server.handle(jsonRpc, verifiedIdentity, bizContext);
```

`McpServer` 实现 `Plugin` SPI，可由 `PluginManager` / `PluginRegistry` 统一注册、许可校验与 `init → start → stop` 生命周期管理。端到端验收见 `逻辑文档/20261230_阶段5测试验证报告.md` 与 `逻辑文档/20261230_阶段6测试验证报告.md`。
