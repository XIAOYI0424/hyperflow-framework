# HyperFlow Framework

通用高并发业务快速开发开源框架：**业务开发者只写纯业务逻辑，其余底座能力由框架完成**，并把稳定性作为第一优先级。

- 定位与设计：[`逻辑文档/20261229_通用高并发业务快速开发开源框架方案.md`](逻辑文档/20261229_通用高并发业务快速开发开源框架方案.md)
- 解耦与稳定性优先设计：[`逻辑文档/20261229_解耦与稳定性优先架构设计.md`](逻辑文档/20261229_解耦与稳定性优先架构设计.md)
- 分阶段实现清单：[`逻辑文档/20261229_分阶段实现清单.md`](逻辑文档/20261229_分阶段实现清单.md)
- SLO 与稳定性基线：[`docs/SLO.md`](docs/SLO.md)
- MCP 契约与 AI 治理边界：[`docs/MCP_CONTRACT.md`](docs/MCP_CONTRACT.md)
- 插件开发指南：[`docs/PLUGIN_GUIDE.md`](docs/PLUGIN_GUIDE.md)
- 生产适配器映射：[`docs/PRODUCTION_ADAPTERS.md`](docs/PRODUCTION_ADAPTERS.md)
- 运维演练手册：[`docs/OPERATIONS_DRILL.md`](docs/OPERATIONS_DRILL.md)
- 错误预算与告警值班 Runbook：[`docs/ERROR_BUDGET_RUNBOOK.md`](docs/ERROR_BUDGET_RUNBOOK.md)
- 版本升级日志：[`CHANGELOG.md`](CHANGELOG.md)

## 核心设计

1. **纯业务内核**：业务层只实现 `BusinessHandler<C, R>`，零框架注解、零基础设施依赖，可脱离容器单测。
2. **外置稳定性管道**：超时、舱壁、限流、熔断、幂等、鉴权、事务、审计、Outbox 均为可编排、可开关、可降级的 `StabilityStage`，与业务代码彻底分离。
3. **依赖单向指向内核**：`framework-domain` 零第三方依赖，由 ArchUnit 在 CI 中强制，违反即构建失败。
4. **AI / MCP 一等公民但底座掌权**：MCP 工具与 AI 生成物统一经 `McpGovernance` 进入 RBAC + 稳定性管道 + 审计 + Outbox；生成物须人工 review 且满足同一 ArchUnit 红线。

## 模块结构

| 模块 | 职责 | 依赖约束 |
|---|---|---|
| `framework-domain` | 纯领域模型、命令、上下文、端口接口、统一结果/异常 | 零第三方依赖 |
| `framework-spi` | `BusinessHandler`、`StabilityStage` 等全部扩展点 | 仅依赖 domain |
| `framework-stability` | 稳定性管道装配器与 P0~P2 阶段实现 | 依赖 spi/domain |
| `framework-metadata` | 元数据编译为版本化 `ExecutionPlan` | 依赖 spi |
| `framework-action` | 业务动作注册与管道装配 | 依赖 spi/stability |
| `framework-adapters` | Inbound / Outbound 适配器 | 依赖 spi |
| `framework-plugins` | 可开关内置插件：`plugin-codegen`、`plugin-ai-mcp`（MCP Server + AI 交付流水线） | 依赖 spi/metadata |
| `app-sample` | 示例业务（订单） | 仅依赖 domain/spi |
| `framework-governance` | ArchUnit 架构红线校验 | 测试依赖全部模块 |

## 快速开始

```bash
mvn -B verify
```

`verify` 会执行编译、单元测试，以及 `framework-governance` 中的 ArchUnit 架构红线校验（Domain 零依赖、依赖方向、模块无环、示例业务与 AI/MCP 插件不得绕过底座），并含负向测试证明红线确实能拦截违规。当前默认构建共 116 项测试全绿（`-Pprod-adapters` 可选生产 Profile 下 120 项），详见 [`逻辑文档/20261229_阶段0测试验证报告.md`](逻辑文档/20261229_阶段0测试验证报告.md)、[`逻辑文档/20261229_阶段1测试验证报告.md`](逻辑文档/20261229_阶段1测试验证报告.md)、[`逻辑文档/20261229_阶段2测试验证报告.md`](逻辑文档/20261229_阶段2测试验证报告.md)、[`逻辑文档/20261229_阶段3测试验证报告.md`](逻辑文档/20261229_阶段3测试验证报告.md)、[`逻辑文档/20261229_阶段4测试验证报告.md`](逻辑文档/20261229_阶段4测试验证报告.md)、[`逻辑文档/20261230_阶段5测试验证报告.md`](逻辑文档/20261230_阶段5测试验证报告.md) 、[`逻辑文档/20261230_阶段6测试验证报告.md`](逻辑文档/20261230_阶段6测试验证报告.md)、[`逻辑文档/20261230_阶段7测试验证报告.md`](逻辑文档/20261230_阶段7测试验证报告.md) 与 [`逻辑文档/20261230_阶段8测试验证报告.md`](逻辑文档/20261230_阶段8测试验证报告.md)。

**阶段 1 已可运行**：声明一个 `ModelDef` → `ModelCompiler` 编译为版本化 `ExecutionPlan` → `CrudHttpAdapter.start(port)` 即自动暴露 REST CRUD 与 `/openapi.json`，请求经超时预算 + 租户舱壁管道执行，数据/列级权限统一在运行时注入。全程纯 JDK、零第三方 compile 依赖。

## 阶段进度

- [x] **阶段 0 · 工程地基与解耦规约**：多模块骨架、Domain 零依赖、核心 SPI、ArchUnit + CI（6 条正向红线 + 1 条负向验证）、SLO 基线、许可证策略
- [x] **阶段 1 · MVP（核心）**：元数据引擎 + ExecutionPlan(Fail-static)、自动 CRUD/REST/OpenAPI、多租户与行/列级数据权限、代码生成、P0 稳定性（超时预算/租户舱壁）、端到端集成（30 项测试全绿）
- [x] **阶段 2 · 稳定性管道完整化（核心）**：令牌桶限流+预热、三态熔断+Fallback、幂等、审计、killSwitch、外部化策略热更新、Transactional Outbox、可降级缓存、分页查询、7 项故障注入验收（55 项测试全绿）
- [x] **阶段 3 · 业务扩展能力（内核）**：领域事件总线（重试+死信+幂等）、工作流引擎（或签/会签/待办）、受理/执行分离、JWT+RBAC、插件生命周期管理、高并发下单全链路样例（73 项测试全绿）
- [x] **阶段 4 · 高并发底座与规模化（内核）**：Snowflake ID、多租户三模式隔离、网关灰度与一键回滚、配置中心 Push 热更新、优雅停机、黄金四指标与容量估算、K8s/Helm 部署清单（86 项测试全绿）
- [x] **阶段 5 · AI / MCP 一等公民**：`plugin-ai-mcp` 契约、需求→元数据→Handler 骨架与人工 review、策略辅助生成、底座治理保持（95 项测试全绿，含生成物实编译与 SLO 验收；提交 `c450ffd`）
- [ ] **阶段 6 · 生产生态适配与插件市场（v3.0，6.1~6.4 内核部分已落地）**：HTTP MCP + JWT 身份、真实 LLM 适配与降级、插件版本治理、生产适配器契约与配置模型、同业务闭环基准与运维演练手册已交付；外部中间件实体与集群压测/PITR 待真实环境 —— 设计见 [`逻辑文档/20261230_阶段6_生产生态适配与插件市场设计.md`](逻辑文档/20261230_阶段6_生产生态适配与插件市场设计.md)，验收见 [`逻辑文档/20261230_阶段6测试验证报告.md`](逻辑文档/20261230_阶段6测试验证报告.md)
- [x] **阶段 7 · 外部中间件实体适配与集群验收（v3.1，Profile 骨架与插件隔离已落地）**：可选 `prod-adapters` Profile、8 端口描述符目录、fail-closed 健康装配、插件类加载隔离与资源配额已交付；实体客户端与集群 7 项故障注入、灰度回滚、PITR、双轨基准待真实环境 —— 设计见 [`逻辑文档/20261230_阶段7_外部中间件实体适配与集群验收设计.md`](逻辑文档/20261230_阶段7_外部中间件实体适配与集群验收设计.md)，验证见 [`逻辑文档/20261230_阶段7测试验证报告.md`](逻辑文档/20261230_阶段7测试验证报告.md)
- [x] **阶段 8 · 生产集群落地与 SLO 持续治理（v4.0，纯 JDK 内核部分已落地）**：错误预算门禁、混沌演练流水线、容量校准、插件签名校验与租户启用白名单已交付；实体中间件与集群实测待真实环境 —— 设计见 [`逻辑文档/20261230_阶段8_生产集群落地与SLO持续治理设计.md`](逻辑文档/20261230_阶段8_生产集群落地与SLO持续治理设计.md)，验证见 [`逻辑文档/20261230_阶段8测试验证报告.md`](逻辑文档/20261230_阶段8测试验证报告.md)

> 生产级外部中间件实体（ShenYu / Nacos+Sentinel / ShardingSphere / Prometheus+Grafana）与集群级压测、PITR 演练需真实环境；当前内核的 MVP 边界见各阶段报告。

## 许可证

Apache License 2.0。核心链路依赖仅限 MIT / Apache-2.0，禁止引入 AGPL / BSL / SUL 等有传染性或商用限制的依赖。
