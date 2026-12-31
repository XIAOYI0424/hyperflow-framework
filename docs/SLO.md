# SLO 与稳定性基线

稳定性优先于功能。本文件定义各阶段的准入目标与红线。

## 目标 SLO（示例基线，随阶段压测校准）

| 指标 | 目标 |
|---|---|
| 可用性 | 99.99% |
| P99 延迟 | < 200 ms |
| 错误预算策略 | 预算耗尽即冻结功能发布，只做稳定性修复 |

## 稳定性优先级

| 优先级 | 机制 |
|---|---|
| P0 | 舱壁隔离（按业务线/租户）、全链路超时预算 |
| P1 | 限流背压（有界队列）、三态熔断降级、killSwitch |
| P2 | 幂等、退避重试、Transactional Outbox、Saga 补偿 |
| P3 | 无状态、优雅停机、灰度与一键回滚、备份 + PITR |
| P4 | 黄金四指标、链路追踪、故障注入演练 |

## 解耦红线（ArchUnit 在 CI 强制）

1. `framework-domain` 零第三方依赖（仅 `java..` 与自身）。
2. 依赖方向单向指向内核；`framework-spi` 不依赖任何具体实现层。
3. 模块间无包循环依赖。
4. `app-sample`（业务模块）只依赖 `domain` 与 `spi`，禁止依赖 `adapters`/`stability`/`action` 具体实现。
5. `plugins`（含 `plugin-ai-mcp` / AI 生成流水线）只依赖 `domain`/`spi`/`metadata`，禁止绕过 `McpGovernance` 直连 `adapters`/`stability`/`action`；AI 生成物只允许 import `java..`/`domain..`/`spi..`。

## AI / MCP 治理红线（阶段 5 起强制）

1. 调用者身份由宿主认证层注入，MCP 客户端不得自报身份；`tools/list` 与 `tools/call` 按调用者自身权限 fail-closed。
2. 所有 MCP 工具调用经 `McpGovernance` 进入同一 RBAC + StabilityPipeline + AuditSink + Outbox；幂等重放不重复写 Outbox。
3. AI 生成物固定 `PENDING_REVIEW`，审批人与提交者必须分离，未审批不得编译生效；策略写入仅限白名单键。
4. AI 生成的新模块必须复验全部 ArchUnit 规则、故障注入清单与 SLO 后方可灰度。
5. 阶段 6 传输红线：MCP 传输层不得绕过 `McpServer` 直连工具；身份只来自宿主 `TokenVerifier`，客户端权限头一律忽略；请求体有界且传输请求经 `McpTransportGuard` 进入稳定性管道；插件须通过许可白名单（MIT/Apache-2.0/BSD-3-Clause）与 SPI 主版本兼容性校验。
6. 阶段 6 生产适配器红线：外部适配器须声明 `ExternalAdapterDescriptor`（许可白名单 + 端口契约），`AdapterRegistry` 在端口覆盖不全或健康探针异常时 fail-closed，禁止作为就绪实例接流。
7. 阶段 7 Profile 红线：可选 `framework-adapters-prod` 仅由 `-Pprod-adapters` 激活；核心模块不得依赖 `adapters.prod..`（ArchUnit 负向验证），默认构建 `mvn -B verify` 必须保持零第三方 compile 依赖；双构建均需通过许可证扫描。
8. 阶段 7 插件隔离红线：插件自有类按 `IsolatedPluginClassLoader` 隔离，Domain/SPI/Metadata 契约类必须父优先共享类型身份；插件数量、配置大小与单插件加载类数受 `PluginQuota` 限制，越界 fail-closed。
9. 阶段 8 持续治理红线：错误预算耗尽或 P99 越界时 `ErrorBudgetGate` 冻结功能发布，仅允许稳定性修复；插件分发须通过 `PluginSignatureVerifier` SHA-256 摘要校验（无摘要 fail-closed）与 `PluginEnablementPolicy` 租户/环境白名单；容量调优经人工审批后热更新生效。详见 `docs/ERROR_BUDGET_RUNBOOK.md`。
10. 阶段 9 发布自动化红线：`CanaryReleaseController` 只做放量/回滚/拒绝判定，不得绕过 `ErrorBudgetGate` 与人工 review；发布须经 `ReleaseReadinessCheck` 全部通过；`ConfigDriftDetector` 检出未审批配置漂移即拒绝放行；自动化不改变业务代码、不放松既有治理红线。
11. 阶段 10 观测与韧性红线：`ShadowTrafficComparator` 差异率越界即拒绝灰度放量；`GovernanceHealthScore` 的 `CRITICAL` 判定须触发发布冻结；追踪与指标导出只产出观测证据，不得绕过 RBAC/稳定性管道/审计/Outbox，不得改变业务代码。
12. 阶段 11 数据治理与调优红线：敏感数据出口必须经 `DataMaskingPolicy` 统一脱敏（SECRET 完全隐藏）；`QueryPlanAnalyzer` 判定全表扫描或高代价查询须拒绝上线/建议优化；`AdaptiveRateTuner` 与 `CapacityForecaster` 只产出建议，须人工审批后经 `PushConfigCenter` 热更新生效，不得自动直改生产策略。
13. 阶段 12 架构演进与知识沉淀红线：`ArchitectureRuleInspector` 检出非法依赖/循环依赖、`ApiCompatibilityChecker` 检出破坏性 API 变更须阻断发布；架构巡检与知识库只产出规则结果与文档资产，不得修改业务代码或绕过人工 review 与错误预算门禁。
14. 阶段 13 发布编排红线：`ReleaseOrchestrator` 不得跨级越序晋级或跳过环境门禁，门禁不通过/`ReleaseConflictDetector` 检出发布冲突/错误预算耗尽即阻断晋级；回滚计划与发布审计由人工审批后执行；编排只做顺序校验、门禁判定与计划生成，不得修改业务代码。
15. 阶段 14 安全与合规红线：`AccessDecisionEngine` 默认拒绝（fail-closed）、显式拒绝优先；`SecretScanner` 命中项不得回显原文进日志/审计；`KeyRotationScheduler` 到期密钥须轮换并记录；`ComplianceAuditChecklist` 任一未通过项须阻断发布；安全内核只产出扫描结果、访问决策与审计报告，不得修改业务代码。
16. 阶段 15 成本治理红线：`ResourceQuotaManager` 配额超限须 fail-closed 拦截、未登记配额默认拒绝；`BudgetAlertEngine` 预算 `EXCEEDED` 须触发告警/冻结；成本调额与配额变更须人工审批后生效；成本治理内核只做计量、配额判定、分摊计算与预警，不得修改业务代码。

## 许可证红线

核心链路依赖限 MIT / Apache-2.0；禁止 AGPL-3.0、BSL、SUL 等有网络传染性或商用分发限制的依赖。

## 故障注入验收清单（阶段 2 起每阶段必过）

| 注入故障 | 期望行为 |
|---|---|
| Redis 宕机 | 降级直连 DB + 收紧限流保护 DB，业务代码零改动 |
| MQ 不可用 | Outbox 累积待投递，恢复后补投，不丢不重 |
| 下游服务超时 | 命中超时预算与熔断，走 Fallback，舱壁隔离 |
| DB 慢查询 | 连接池舱壁限流 + 熔断，核心链路保活 |
| 元数据服务不可用 | 运行节点沿用本地 `ExecutionPlan`（Fail-static） |
| 单租户流量突刺 | 仅影响该租户舱壁 |
| 单模块发布故障 | 灰度 + 秒级回滚，故障限制在该模块舱壁 |
