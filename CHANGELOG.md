# Changelog

所有重要变更按版本归档。版本策略见 `逻辑文档/20261230_阶段6_生产生态适配与插件市场设计.md` §2.4：
内核 API 破坏性变更升主版本，新增 SPI 与非破坏性能力升次版本，修复升修订号。

## 文档 · README 总体架构图重绘（2027-01-02）

- 替换 README「架构总览」下的局部旧图：新增覆盖全部 11 个默认模块、`framework-adapters-prod` 可选 Profile、`framework-plugins`、质量门禁与交付运维（ArchUnit / CI / deploy）的**总体分层架构图**，明确实线（编译期依赖，与 ArchUnit 13 条红线一致）与虚线（运行时装配/调用与门禁）语义；补一张运行时请求与数据流图（认证→稳定性管道→CRUD/动作/身份→存储→可观测）。
- 依赖铁律说明同步细化到逐层允许依赖方向。

## 文档 · README 徽章与测试表述修复（2027-01-02）

- 修复 README 徽章 `tests-268 / 297` 易被误读为「268/297 未全过」的问题：拆分为 `default tests-268 pass` 与 `prod tests-297 pass` 两枚明确徽章，并新增真实 GitHub Actions CI 状态徽章（替换静态 Build 徽章）。
- 优化 README：快速开始改为跨平台 classpath 分隔符；完整示例补 `dist/hyperflow-demo.jar` 前置构建依赖；测试与质量门禁表补 CI 状态链接与脱敏门禁行，修复代码块闭合格式。
- `scripts/check-project-numbers.sh` 新增徽章数字校验，防止 README 徽章与实际测试数漂移；`scripts/build-runnable-jar.sh` 改用 `jar -C` 直接合并编译产物，省去临时目录与批量删除。
- 实测复核：`mvn -B verify` 268/268、`-Pprod-adapters` 297/297、电商与答题一键验收（`ECOMMERCE_ALL_SUITES_OK` / `QUIZ_ALL_SUITES_OK`）全部通过。

## 修复 · GitHub CI 编译失败（2027-01-02）

- 根因：`.gitignore` 中 `data/` 为任意层级匹配，误忽略 `framework-spi/.../spi/data/` 下 6 个 Java 源文件（`RecordChecks`、`RecordOperation`、`RecordQueries`、`RecordQuery`、`RecordQueryResult`、`SequencerPort`），导致本地构建正常而 CI 检出缺文件编译失败。
- 修复：`.gitignore` 改为根目录限定 `/data/`、`/dist/`；补提交 6 个 SPI 源文件；CI 新增 `Gitignore source guard` 防止源码包再次被忽略。

## 文档 · 统一使用手册与文档整理（2027-01-02）

- 新增 `docs/MANUAL.md`：一站式使用手册（环境与安装、5 分钟上手、模型声明规范、业务动作与并发/事务范式、HTTP API 契约、身份权限与安全基线、存储选型、稳定性与治理、部署运维、验收排障、文档地图），按角色给出阅读路径。
- `README.md` / `docs/GETTING_STARTED.md` / `逻辑文档/INDEX.md` 同步将手册设为推荐入口；修正 README 中电商示例验收套件的过时数字表述（115/59/并发/24/9 与 81/56/并发/25/7）。

## 工程 · 文件整理与脱敏门禁（2027-01-02）

- 清理工作区遗留的构建日志与本地运行时数据（`*.log`、`data/`、`dist/`，均为已忽略的生成物）；跟踪文件 0 未跟踪、0 断链、INDEX 100% 覆盖。
- 新增 `scripts/check-sanitize.sh` 并接入 `.github/workflows/ci.yml`：扫描全部受控文件，拦截内网 IP、SSH 端口、个人路径、私钥与真实令牌（排除测试夹具占位地址与公开 demo 账号）。

## v11.0（阶段 15 · 成本治理与资源配额闭环，2026-12-31）

- 新增 `UsageMeter`：按租户/模块归集请求数、存储量与计算量，支持租户汇总与快照。
- 新增 `ResourceQuotaManager`：按租户登记配额上限，超限 fail-closed 拦截；未登记配额默认拒绝。
- 新增 `ChargebackCalculator`：直接成本折算与共享成本按用量比例分摊（零用量均分）。
- 新增 `BudgetAlertEngine`：NORMAL/WARN/CRITICAL/EXCEEDED 预算分级与冻结判定。
- 新增 `CostAllocationReporter`：成本归属报告聚合与超预算租户标记。
- 默认构建 155 项 / Profile 159 项测试全绿，详见 `逻辑文档/20261231_阶段15测试验证报告.md`；设计见 `逻辑文档/20261231_阶段15_成本治理与资源配额闭环设计.md`。

## v10.0（阶段 14 · 安全加固与合规审计，2026-12-31）

- 新增 `SecretScanner`：API key / password / token / 身份证 / 银行卡敏感信息扫描，命中项脱敏输出不回显原文。
- 新增 `AccessDecisionEngine`：角色/资源/动作/环境策略判定，默认拒绝（fail-closed），显式拒绝优先。
- 新增 `KeyRotationScheduler`：密钥到期判定、轮换标记 RETIRED 与轮换日志。
- 新增 `ComplianceAuditChecklist`：7 项合规检查自动判定与可归档报告。
- 新增 `SecurityIncidentTracker`：安全事件分级、状态流转与检索。
- 默认构建 150 项 / Profile 154 项测试全绿，详见 `逻辑文档/20261231_阶段14测试验证报告.md`；设计见 `逻辑文档/20261231_阶段14_安全加固与合规审计设计.md`。
- 2026-12-31 复核：双构建 150/154 全绿，治理红线无回退；阶段 15 设计与内核启动。

## v9.0（阶段 13 · 多环境发布编排与变更影响闭环，2026-12-31）

- 新增 `EnvironmentTopology`：多环境链路（DEV→STAGING→CANARY→PROD）与晋级顺序校验，禁止跨级越序。
- 新增 `ReleaseOrchestrator`：按环境门禁逐级晋级，记录晋级/阻断/回滚事件与汇总统计。
- 新增 `ChangeImpactPropagator`：结合 `DependencyGraph` 传播变更影响并映射回归测试集。
- 新增 `ReleaseConflictDetector`：并发发布的同模块版本冲突与模块重叠检测。
- 新增 `RollbackPlanner`：按环境逆序生成回滚检查点。
- 新增 `ReleaseAuditLog`：发布决策事件不可变追加归档与检索。
- 默认构建 145 项 / Profile 149 项测试全绿，详见 `逻辑文档/20261231_阶段13测试验证报告.md`；设计见 `逻辑文档/20261231_阶段13_多环境发布编排与变更影响闭环设计.md`。
- 2026-12-31 复核：双构建 145/149 全绿，治理红线无回退；阶段 14 设计与内核启动。

## v8.0（阶段 12 · 架构演进与知识沉淀，2026-12-31）

- 新增 `ArchitectureRuleInspector`：按分层允许矩阵巡检非法依赖、未知层与循环依赖，输出可审计报告。
- 新增 `DependencyGraph`：传递依赖闭包、变更影响面（反向闭包）与循环依赖检测。
- 新增 `ApiCompatibilityChecker`：SPI/契约 API 兼容性检查，删除/签名变更/主版本变化判为破坏性。
- 新增 `AdrRegistry`：架构决策记录登记、状态流转与关键字检索。
- 新增 `KnowledgeBase`：运维知识条目按关键字与标签检索。
- 默认构建 138 项 / Profile 142 项测试全绿，详见 `逻辑文档/20261231_阶段12测试验证报告.md`；设计见 `逻辑文档/20261231_阶段12_架构演进与知识沉淀设计.md`。
- 2026-12-31 复核：双构建 138/142 全绿，治理红线无回退；阶段 13 设计与内核启动。

## v7.0（阶段 11 · 数据治理与智能调优，2026-12-31）

- 新增 `DataMaskingPolicy`：PUBLIC/INTERNAL/SENSITIVE/SECRET 四级数据分类与出口统一脱敏。
- 新增 `DataRetentionPolicy`：按数据分级配置保留周期与归档/清理动作，到期判定可审计。
- 新增 `QueryPlanAnalyzer`：扫描类型/索引/代价分析，识别全表扫描与高代价查询并给出优化建议。
- 新增 `AdaptiveRateTuner`：按错误率/P99/饱和度自适应调整限流与舱壁，建议经人工审批后生效。
- 新增 `CapacityForecaster`：最小二乘线性回归预测下一周期 QPS 并给出扩容/收紧建议。
- 默认构建 132 项 / Profile 136 项测试全绿，详见 `逻辑文档/20261231_阶段11测试验证报告.md`；设计见 `逻辑文档/20261231_阶段11_数据治理与智能调优设计.md`。
- 2026-12-31 复核：双构建 132/136 全绿，治理红线无回退；阶段 12 设计与内核启动。

## v6.0（阶段 10 · 可观测深化与韧性治理，2026-12-31）

- 新增 `TraceRecorder`：traceId 贯通、span 父子关系、耗时与错误状态记录、按 traceId 聚合与结构化导出。
- 新增 `PrometheusTextExporter`：把 `MetricsRegistry` 快照渲染为 Prometheus 文本格式（黄金四指标 + 告警）。
- 新增 `ShadowTrafficComparator`：灰度前影子流量新旧版本等价性比对与差异率门禁。
- 新增 `IncidentDrillPlaybook`：应急演练剧本（步骤/负责人/超时/回滚点）执行与结果归档。
- 新增 `GovernanceHealthScore`：治理健康加权评分与分级（HEALTHY / AT_RISK / CRITICAL）。
- 默认构建 127 项 / Profile 131 项测试全绿，详见 `逻辑文档/20261231_阶段10测试验证报告.md`；设计见 `逻辑文档/20261231_阶段10_可观测深化与韧性治理设计.md`。
- 2026-12-31 复核：双构建 127/131 全绿，治理红线无回退；阶段 11 设计与内核启动。

## v5.0（阶段 9 · 发布自动化与弹性治理闭环，2026-12-31）

- 新增 `CanaryReleaseController`：灰度放量/自动回滚状态机，接入 `ErrorBudgetGate` 按 SLO 自动决策放量或秒级回滚。
- 新增 `BurnRateDetector`：多窗口错误预算燃烧率快/慢燃烧分级告警。
- 新增 `ReleaseReadinessCheck`：发布前准入检查（错误预算、P99、混沌演练、插件签名）。
- 新增 `ConfigDriftDetector`：审批基线比对检出配置漂移（MISSING/MODIFIED/UNAPPROVED）。
- 新增 `ComplianceReporter`：治理合规报告聚合归档。
- 默认构建 122 项 / Profile 126 项测试全绿，详见 `逻辑文档/20261231_阶段9测试验证报告.md`；设计见 `逻辑文档/20261231_阶段9_发布自动化与弹性治理闭环设计.md`。
- 2026-12-31 复核：双构建 122/126 全绿，治理红线无回退；阶段 10 设计与内核启动。

## v4.0（阶段 8 · 生产集群落地与 SLO 持续治理，纯 JDK 内核部分已落地）

- 新增 `ErrorBudgetGate`：可用性 99.99% / P99 < 200ms 错误预算门禁，预算耗尽冻结功能发布、稳定性修复始终放行。
- 新增 `ChaosDrillPipeline`：按周/按版本执行 7 项故障注入并比对基线，产出可归档演练证据。
- 新增 `CapacityCalibrator`：按实测 DB QPS/读写比/写放大与安全系数倒推前端安全 QPS 并给出限流/舱壁/超时建议。
- 新增 `PluginSignatureVerifier`（SHA-256 摘要校验与密钥轮换）与 `PluginEnablementPolicy`（按租户/环境启用白名单，默认 fail-closed）。
- 新增 `docs/ERROR_BUDGET_RUNBOOK.md` 与 `docs/SLO.md` 阶段 8 治理红线、`docs/PLUGIN_GUIDE.md` 分发安全章节。
- 默认构建 116 项 / Profile 120 项测试全绿，详见 `逻辑文档/20261230_阶段8测试验证报告.md`；实体中间件与集群实测待真实环境。
- 2026-12-31 复核：双构建 116/120 全绿，治理红线无回退；阶段 9 设计与内核启动。

## v3.1（阶段 7 · 外部中间件实体适配与集群验收，Profile 骨架已落地）

- 新增可选 Maven Profile `prod-adapters` 与 `framework-adapters-prod` 模块：`ProductionAdapterCatalog`（8 端口描述符与许可白名单）、`ProductionAdapterBootstrap`（fail-closed 健康探针与 `bindProbe` 装配接口）。
- 新增 ArchUnit 红线 `coreMustNotDependOnProdAdapters`、`prodAdaptersMustStayWithinContractBoundary` 与负向验证；CI 增加 Profile 双构建与许可证扫描。
- 新增插件类加载隔离与资源配额：`IsolatedPluginClassLoader`（Domain/SPI/Metadata 契约父优先）、`PluginIsolationManager`、`PluginQuota`，`PluginRegistry` 强制插件数量与配置大小上限。
- 默认构建 111 项 / Profile 115 项测试全绿，详见 `逻辑文档/20261230_阶段7测试验证报告.md`；实体客户端与集群验收待真实环境，见 `逻辑文档/20261230_阶段7_外部中间件实体适配与集群验收设计.md`。
- 2026-12-31 复核：双构建 111/115 全绿，治理红线无回退；阶段 8 设计文档 `逻辑文档/20261230_阶段8_生产集群落地与SLO持续治理设计.md` 入库。

## v3.0（阶段 6 · 生产生态适配与插件市场，6.1~6.4 内核部分已落地）

- 新增 `McpTransport` / `McpTransportGuard` SPI 与 `McpHttpTransport`（`/mcp`、`/mcp/health`、Bearer Token 身份、有界请求、稳定性守护、幂等键命名空间隔离）。
- 新增 `LlmAiModelAdapter`（`AiModel` SPI，JDK HttpClient、超时与配额、OpenAI 兼容响应、fail-closed 降级）。
- 新增 `PluginDescriptor` / `PluginRegistry`（许可白名单、语义化版本、SPI 主版本兼容性校验），`docs/PLUGIN_GUIDE.md` 与 `CHANGELOG.md`。
- 新增 `ExternalAdapterDescriptor` / `AdapterHealthProbe` SPI 与 `AdapterRegistry`（许可白名单、8 端口严格覆盖、健康探针 fail-closed），`deploy/production-adapters.yaml` 与 `docs/PRODUCTION_ADAPTERS.md`。
- 新增同订单模块闭环基准 `Stage6ClosedLoopBenchmarkTest` 与 `docs/OPERATIONS_DRILL.md`（7 项故障注入、灰度回滚、PITR 演练手册）。
- 新增 ArchUnit 红线 `mcpTransportMustNotBypassServer` 与负向验证；107 项测试全绿，详见 `逻辑文档/20261230_阶段6测试验证报告.md`。
- 外部中间件实体与集群压测/PITR 复验待真实环境，见 `逻辑文档/20261230_阶段6_生产生态适配与插件市场设计.md`。

## v2.0（阶段 5 · AI / MCP 一等公民，2026-12-30）

- 新增 `plugin-ai-mcp`：MCP JSON-RPC 2.0 契约、9 个受治理工具、按调用者自身权限过滤 `tools/list` 与执行 `tools/call`。
- 新增 `McpGovernance` SPI 与 `PipelineMcpGovernance` 宿主实现：RBAC → `StabilityPipeline` → `AuditSink` → `Outbox`；幂等重放不重复投递。
- 新增 `AiModel` SPI、`RuleBasedAiModel`、`AiDraftService` 人工 review 门禁（禁止自审）、`HandlerSkeletonGenerator`（只 import java/domain/spi）、`PolicyAdvisor`（限流/舱壁/超时建议）。
- 新增 ArchUnit 红线 `aiMcpPluginsMustNotBypassGovernance` 与负向验证；AI 生成物源码实编译并执行、验证故障注入与 SLO。
- 新增 `docs/MCP_CONTRACT.md`、`docs/SLO.md` AI/MCP 治理红线；95 项测试全绿；提交 `c450ffd`。

## v1.0（阶段 4 · 高并发底座与规模化，2026-12-30）

- 新增 Snowflake ID、多租户三模式隔离、网关灰度与一键回滚、配置中心 Push 热更新、优雅停机、黄金四指标与容量估算、K8s/Helm 部署清单。
- 86 项测试全绿；提交 `ce0cfb3`。

## v0.5（阶段 3 · 业务扩展能力，2026-12-29）

- 新增领域事件总线（重试+死信+幂等）、工作流引擎（或签/会签/待办）、受理/执行分离、JWT+RBAC、插件生命周期管理、高并发下单全链路样例。
- 73 项测试全绿；提交 `688f2da`、`3257686`。

## v0.3（阶段 2 · 稳定性管道完整化，2026-12-29）

- 新增 `StabilityPipeline`、令牌桶限流+预热、三态熔断+Fallback、幂等、审计、killSwitch、策略热更新、Transactional Outbox、可降级缓存、分页查询与 7 项故障注入验收。
- 55 项测试全绿；提交 `f143726`、`b00a707`。

## v0.1（阶段 0~1 · 工程地基与 MVP，2026-12-29）

- 多模块骨架、Domain 零依赖、核心 SPI、ArchUnit 红线与负向验证、SLO 基线、许可证策略。
- 元数据引擎 + 版本化 `ExecutionPlan`(Fail-static)、自动 CRUD/REST/OpenAPI、多租户与行/列级权限、代码生成、P0 超时预算与租户舱壁。
- 30 项测试全绿；提交 `c0b6f87`、`b2dacd4`、`a54a926`。

## 补齐阶段 A（2026-12-31 · 治理内核接入主运行时）

- 新增 SPI `FieldMasker` / `TraceSink`；`DataMaskingPolicy implements FieldMasker`，`CrudEngine` 新增可选 `FieldMasker` 构造重载并在 `project()` 出口统一脱敏。
- 新增 `TraceStage`（framework-stability，接入 `StabilityPipeline`）与 `TraceRecorder implements TraceSink`，主链路自动记录 traceId/耗时/错误 span。
- `CrudHttpAdapter` 新增 `withMetrics` / `withTracer` / `withAccessControl` / `withQuota` 与 `/metrics`（Prometheus 文本）端点；访问决策默认拒绝（403）、配额达到上限 fail-closed（429）。
- 新增 `ReleaseCoordinator`：串联 `ReleaseReadinessCheck` → `CanaryReleaseController`（+`ErrorBudgetGate`）→ `ReleaseOrchestrator` → `ReleaseAuditLog`。
- `ResourceQuotaManager` 超限判定修正为 `>=`（达到上限即拒绝新请求）。
- 新增 `StageAGovernanceWiringTest`（7 项）；默认构建 162 项 / Profile 166 项测试全绿。

## 补齐阶段 B（2026-12-31 · 持久化存储与可启动服务入口）

- 新增 `FileRecordStore`（纯 JDK 文件持久化 `RecordStorePort` 适配器，类型化编码 + 临时文件原子替换，重启后数据不丢）。
- 新增 `HyperFlowServer` 可启动服务入口（`start(port, dataDir)` / `main`），自动编译 Order 模型并挂载超时/舱壁/追踪/幂等/审计/脱敏/指标，暴露 `/api/t_order`、`/openapi.json`、`/metrics`。
- 修复 `AuditStage` 空值导致 `CollectingAuditSink` 抛 NPE 的真实缺陷（null 字段归一化 + 事件 Map 空值容忍）；HTTP 入口增加 500 兜底。
- 新增 `FileRecordStoreTest`（2 项）与 `HyperFlowServerTest`（1 项，重启数据不丢）；默认 165 项 / Profile 169 项测试全绿。

## 补齐阶段 C（2026-12-31 · adapters 治理拆分）

- 新增 `framework-control` 模块（仅依赖 framework-spi）：迁入 `control.slo` / `control.finops` / `control.security` / `control.release` / `control.architecture` / `control.governance` / `control.chaos` / `control.observability`（含 MetricsRegistry），主代码 40 类 + 测试 9 类。
- `framework-adapters` 收敛为 I/O 适配（auth/cache/config/eventbus/gateway/http/id/mcp/observability/outbox/production/shutdown/store/tenant），包数 22 → 14。
- ArchUnit 新增 `Control` 层红线（仅访问 SPI/Domain），`Adapters` 允许访问 `Control`，SPI/Plugins 禁止依赖 `Control`；更新模块扫描断言。
- 双构建不回归：默认 165 项 / Profile 169 项测试全绿。

## 补齐阶段 D（2026-12-31 · 跨阶段组合场景、覆盖率门禁与文档校验）

- 新增 `StageDCombinedScenarioTest`（2 项）：下单→稳定性管道→Outbox→事件总线→指标→发布编排→合规审计清单全链路组合验收，含降级拒绝场景。
- 新增 `scripts/check-test-counts.sh` 与 CI 步骤：校验 README 声明的测试数与默认构建 surefire 报告一致，不一致即 CI 失败。
- 根 `pom.xml` 接入 `jacoco-maven-plugin 0.8.12`（prepare-agent/report/check，BUNDLE 行覆盖率 >= 30%）；受本地 Windows 中文路径编码影响本地无数据，门禁由 Ubuntu CI 实测验证。
- 默认构建 167 项 / Profile 171 项测试全绿。

## 补齐阶段 E（2026-12-31 · 可靠 JSON 与 JWKS 认证）

- 新增 `control.json.JsonCodec`：纯 JDK 完整 JSON 解析/序列化（嵌套对象/数组、完整转义、Long/Double/Boolean/null），`CrudHttpAdapter` 改用该解析并删除手写扁平解析，`OpenApiGenerator.toJson` 委托序列化。
- 新增 `adapters.auth.JwksTokenVerifier`：纯 JDK RS256 JWT 校验（解析 JWKS RSA 公钥、校验 alg/kid/SHA256withRSA 签名/exp，提取 sub/tenant/roles/perms），实现 `TokenVerifier` SPI，可与 `HeaderTokenVerifier` 组合。
- 新增 `StageEJsonAndJwksTest`（2 项）；默认构建 169 项 / Profile 173 项测试全绿。

## 补齐阶段 F（2026-12-31 · 真实 JDBC 持久化适配器）

- 新增 `adapters.store.JdbcRecordStore`（纯 JDK `java.sql` DataSource，通用表 `hf_records` + JSON 负载 + PreparedStatement，自动建表）。
- `framework-adapters` 新增 HSQLDB `2.7.4` test 作用域依赖（BSD-3-Clause），用于真实 SQL 集成验证。
- 新增 `JdbcRecordStoreTest`（2 项）：跨 DataSource 持久化与类型往返、重复 ID 拒绝、CrudEngine 全流程走 JDBC。
- 默认构建 171 项 / Profile 175 项测试全绿。
- 备注：HSQLDB 仅 test 作用域，不进入默认构建 compile 依赖；生产数据库驱动由宿主提供。

## 补齐阶段 G（2026-12-31 · 覆盖率门禁提升与治理工具接入）

- `CrudHttpAdapter` 新增 `withEndpoint` 支持注册额外治理端点。
- `HyperFlowServer` 新增 `/compliance`（`ComplianceAuditChecklist` 实时报告 + `SecretScanner` 环境自检）与 `/tuning`（`AdaptiveRateTuner` 建议 + `CapacityForecaster` 容量预测）端点，接入 MetricsRegistry 真实快照。
- JaCoCo 行覆盖率门禁由 30% 提升至 40%（Ubuntu CI 实测）。
- `HyperFlowServerTest` 新增 1 项端点测试；默认构建 172 项 / Profile 176 项测试全绿。

## 补齐阶段 H（2026-12-31 · SpotBugs 静态门禁与并发加固）

- 根 `pom.xml` 接入 `spotbugs-maven-plugin 4.8.6.6`（`verify` 阶段 `check`，`effort=Max`、`threshold=High`、`failOnError=true`），本地 9 个含代码模块均 0 高危缺陷。
- `CrudHttpAdapter` 为 HttpServer 配置 8 线程守护线程池，支持并发请求处理。
- 新增 3 项并发测试：FileRecordStore（8×50=400 并发写入不丢）、JdbcRecordStore（4×25=100 并发 SQL 写入不丢）、HyperFlowServer（8×10=80 并发 HTTP 创建全部 201 且记录数一致）。
- 并发测试暴露 HSQLDB `shutdown=true` 在并发连接开关时的锁竞争问题，已记录并规避（并发场景不启用、结束显式 SHUTDOWN）。
- 默认构建 175 项 / Profile 179 项测试全绿。

## 补齐阶段 I（2026-12-31 · 分析知识工具接入与覆盖率校准）

- `ArchitectureRuleInspector` 分层矩阵新增 Control 层；`HyperFlowServer` 新增 `/audit/architecture`（真实模块依赖巡检）、`/adr`（3 条已接受架构决策）、`/knowledge`（运维知识关键字+标签检索）、`/query-plan[?mode=scan]`（主键/全表扫描计划分析）端点。
- JaCoCo 行覆盖率门禁 40% → 70%（实测各模块 75.0%~100.0%）。
- `HyperFlowServerTest` 新增 1 项端点测试；默认构建 176 项 / Profile 180 项测试全绿。

## 补齐阶段 J（2026-12-31 · domain 覆盖率补测）

- CI 实测 `framework-domain` 单模块行覆盖率 53.8%，低于 70% 门禁；新增 5 项 domain 测试（Entity equals/hashCode/null 守卫、Order 空值守卫、Result 自定义消息、BizException 双构造器、BizContext 空属性）提升至 98.1%。
- 覆盖率测量口径修正：单模块门禁只统计本模块测试覆盖，本地改用 ASCII 路径 `-Djacoco.destFile/-Djacoco.dataFile` 单模块实测。
- 默认构建 181 项 / Profile 185 项测试全绿。

## 补齐阶段 J（续）（2026-12-31 · action 模块覆盖率补测）

- CI 实测 `framework-action` 单模块行覆盖率 63%，低于 70% 门禁；新增 `CrudEngineTest`(3 项，含 FieldMasker 脱敏/分页/self 行权限/校验)、`AcceptExecuteDispatcherTest`(2 项，受理凭据/幂等/独立执行端)、`PageResult` 断言，提升至 92.6%。
- 修复 `AcceptExecuteDispatcher` 空白（非 null）requestId 未生成随机凭据的边界缺陷。
- 逐模块实测覆盖率：stability 75.0%、control 71.8%、metadata 90.1%、plugins 76.1%、app-sample 100.0%、adapters 84.4%、action 92.6%、domain 98.1%，全部满足 70% 门禁。
- 默认构建 186 项 / Profile 190 项测试全绿。

## 补齐阶段 K（2026-12-31 · Redis RESP 客户端与缓存适配器）

- 新增 `adapters.prod.redis.RespClient`：纯 JDK RESP2 协议客户端（Socket 直连，命令数组编码，全部回复类型解析，`-ERR` 抛 `RedisProtocolError`）。
- 新增 `adapters.prod.redis.RedisCachePort implements CachePort`（GET/SETEX/DEL/PING），宕机抛异常由 ResilientCache 降级直连 DB；探针绑定 `cache` 端口实现就绪治理。
- 新增测试用 `FakeRespServer`（真实 RESP2 协议，close 强制断开连接模拟宕机）与 `RedisRespAdapterTest`(4 项)。
- 默认构建 186 项 / Profile 194 项测试全绿。

## 补齐阶段 L（2026-12-31 · JDBC 读写分离与分片路由）

- 新增 `adapters.prod.sharding.ShardingRecordStore`：主键哈希取模路由到 N 分片，findAll 广播合并。
- 新增 `adapters.prod.sharding.ReadWriteSplittingStore`：写主读轮询读写分离。
- HSQLDB 双库真实集成验证（路由一致性/广播合并/两库分布/改删路由/读轮询游标）。
- `recordStore` 端口健康探针绑定；默认构建 186 项 / Profile 197 项测试全绿。

## 补齐阶段 M（2026-12-31 · Nacos/HTTP 事件/ShenYu 网关适配器）

- 新增 `adapters.prod.nacos.NacosPolicyPort implements PolicyPort`：Nacos HTTP OpenAPI 对接（properties 存储、热更新即时生效、fail-closed）。
- 新增 `adapters.prod.mq.HttpEventPublisher`：OutboxRelay 的 HTTP JSON 收口发布器（非 2xx/超时保留待投）。
- 新增 `adapters.prod.gateway.ShenYuRouteRegistrar`：路由元数据（uri/upstream/grayWeight）POST 到 ShenYu Admin。
- 修复全部 prod HTTP 客户端 ping/请求无超时导致挂死的真实缺陷（补 3s 请求超时）；fake server 补 server.start()。
- ArchUnit 红线更新：prod 允许依赖 control（治理内核）；`StageMProdHttpAdaptersTest`(5 项)。
- 默认构建 186 项 / Profile 202 项测试全绿。

## 补齐阶段 N（2026-12-31 · prod 启动模式与 8 端口装配）

- `HyperFlowServer.start` 重构为注入式（新增 `start(port, RecordStorePort, storeLabel)` 重载），`Running.adapter()` 暴露 CRUD 适配器。
- 新增 `ProdRuntimeConfig` record（14 项生产参数，fail-fast 构造校验）与 `ProdHyperFlowServer.start(port, config)` 生产模式启动入口。
- 生产模式 7 步装配：分片存储 → Redis RESP → Nacos → HTTP 事件 → ShenYu → 8 探针绑定 → fail-closed 门禁 → 启动 HTTP + 注册路由。
- 新增 `ProdHyperFlowServerStartupTest`(3 项：全端口就绪+分片 CRUD+ShenYu 注册 / Redis 宕机拒绝启动 / 空分片 fail-fast)。
- 默认构建 186 项 / Profile 202 项测试全绿。

## 补齐阶段 O（2026-12-31 · 认证门面统一与 JSON BigDecimal）

- 新增 `adapters.auth.UnifiedTokenVerifier`：按 JWT 头部 alg 自动路由到 HS256 或 RS256 校验器。
- `JsonCodec` 小数解析改为 BigDecimal，write 支持 BigDecimal.toPlainString()。
- 默认构建 188 项 / Profile 207 项测试全绿。

## 补齐阶段 P（2026-12-31 · 类型化 JDBC 列存储）

- 新增 `adapters.prod.sharding.TypedJdbcRecordStore`：按 `ExecutionPlan` DDL 建类型化列（BIGINT/VARCHAR/DECIMAL/BOOLEAN/TIMESTAMP），`bindParam` 按列类型调用 `setLong`/`setString`/`setBigDecimal`/`setBoolean`/`setTimestamp`，消除 JSON CLOB 方案的精度与查询劣势。
- `ensureSchema` 拆分多语句执行，`CREATE TABLE IF NOT EXISTS` + `CREATE INDEX IF NOT EXISTS` 支持重复初始化。
- 新增 `TypedJdbcRecordStoreTest`(2 项)：DECIMAL 精度恢复、BOOLEAN 恢复、重复 ID 拒绝、CRUD 生命周期。
- 默认构建 188 项 / Profile 207 项测试全绿。

## 补齐阶段 Q（2027-01-01 · 统一认证接入 HTTP 入口与 PMD 门禁）

- `CrudHttpAdapter` 新增 `withTokenVerifier`：配置后无有效 Bearer token 即 401（fail-closed）。
- `WorkflowEngine.advance` 循环尾 `continue` 重构为 if-else 消除 PMD `AvoidBranchingStatementAsLastInLoop` 违规。
- 根 `pom.xml` 接入 `maven-pmd-plugin 3.26.0`（verify 阶段 `check`，`minimumPriority=2`，`failOnViolation=true`）。
- 新增 `StageQTokenAuthTest`(2 项：有效 token 200/无 token 401/篡改 token 401)。
- 默认构建 190 项 / Profile 211 项测试全绿。

## 补齐阶段 Q+R（2027-01-01 · 认证接入 HTTP 入口 / PMD 门禁 / 冒烟测试 / 文档校验扩展）

- `CrudHttpAdapter` 新增 `withTokenVerifier`：配置后无有效 Bearer token 即 401（fail-closed）。
- 根 `pom.xml` 接入 `maven-pmd-plugin 3.26.0`（verify 阶段 check）与 `spotbugs-maven-plugin`；修复 WorkflowEngine 循环尾 continue 违规。
- 新增 `StageRSmokeTest`：可运行服务全 11 个端点逐一冒烟（CRUD/OpenAPI/Prometheus/合规/调优/架构巡检/ADR/知识/查询计划/DELETE）。
- 扩展 `scripts/check-test-counts.sh` 至模块数/SPI 数/端口数校验。
- 默认构建 191 项 / Profile 212 项测试全绿。

## 补齐阶段 S（2027-01-01 · 文档数字校验全面接入 CI）

- README 新增「项目数字基线」段落（11 模块 / 34 SPI / 8 端口 / 13 ArchUnit 规则 / 191 测试）。
- 重写 `scripts/check-project-numbers.sh`：硬性校验 5 项数字，兼容 Markdown 加粗标记。
- CI 新增 `Documentation project numbers guard` 步骤。

## 补齐阶段 T（2027-01-01 · 运维演练证据归档脚手架）

- 新增 `PitrRestoreSimulator`：全量备份 + 增量 WAL 定点恢复到 T-1s，记录 RPO/RTO/恢复记录数。
- 新增 `DrillEvidenceReport`：汇总 7 项故障注入、灰度回滚、PITR 恢复的结构化 JSON 证据。
- 新增 `StageTDrillEvidenceTest`：7 项故障 + 灰度回滚 + PITR 共 9 条证据逐项本地复验。
- 默认构建 192 项 / Profile 213 项测试全绿。

## 补齐阶段 U（2027-01-01 · 优雅停机接入 HTTP 入口与探针）

- `CrudHttpAdapter` 接入 `GracefulShutdown`：drain 期间新请求 503 `SHUTTING_DOWN`，在途请求排空；新增 `/health/live`、`/health/ready` 探针与 `drain()` 便捷方法。
- `HyperFlowServer.Running` 装配门控，暴露 `drain()`/`shutdown()`，`close()` 先排空再关闭。
- 加固 `FileRecordStore.saveTable`：唯一临时文件名 + 有限重试，消除 Windows 并发持久化 `AccessDeniedException` 竞态。
- 新增 `StageUGracefulShutdownHttpTest`(2)：探针、drain 拒绝、在途排空端到端验证。
- 默认构建 196 项 / Profile 217 项测试全绿。

## 补齐阶段 V（2027-01-01 · 生产就绪探针联动与 CI 依赖升级）

- `CrudHttpAdapter.withReadyProbe` + `HyperFlowServer.start(..., readyProbe)`：`/health/ready` 联动外部健康快照（DRAINING / UNHEALTHY）。
- `ProdHyperFlowServer` 注入 `bootstrap::allHealthy` 就绪探针，暴露 `drain()`/`shutdown()` 门面。
- CI `actions/setup-java@v4` → `@v5` 消除弃用告警。
- `StageUGracefulShutdownHttpTest` 追加就绪探针联动用例；默认构建 197 项 / Profile 218 项测试全绿。

## 补齐阶段 W（2027-01-01 · 测试网页与大量数据提交模拟器）

- 新增 `web-demo/`：单文件测试网页 `index.html`（连接/健康检查、订单 CRUD、浏览器内轻量批量模拟、治理端点查看）、`load/MassSubmitSimulator.java`（JDK 21 单文件压测模拟器，弱硬件保守默认 + 重试 + 清理）、`README.md`。
- `CrudHttpAdapter` 新增 `withStaticSite`（静态目录托管，含目录穿越防护）与 `withCors`（可选跨域 + OPTIONS 预检）。
- `HyperFlowServer` 支持 `/demo/` 静态页挂载与 CORS 配置（参数 3/4 或环境变量/系统属性）。
- 新增 `StageWWebDemoTest`(2)；默认构建 199 项 / Profile 220 项测试全绿。

## 补齐阶段 X（2027-01-01 · 通用启动器与业务动作 HTTP 路由）

- 新增 `JsonCommand`（domain）：通用 JSON 业务命令，保持 domain 零第三方依赖。
- 新增 `HyperFlowApplication`（adapters.http）：只声明 ModelDef + BusinessHandler 即可自动装配 CRUD/稳定性管道/动作路由/探针/指标/优雅停机/可选认证/CORS/静态页。
- `POST /actions/{name}` 接入 `ActionRegistry`：支持 `BusinessHandler<JsonCommand,R>` 与强类型命令 + 解码器；业务动作同样受稳定性管道、认证与停机门控保护。
- 新增 `JsonCommandTest`(3)、`StageXApplicationTest`(2)；默认 204 项 / Profile 225 项测试全绿。

## 补齐阶段 Y（2027-01-01 · 声明式模型配置、校验规则与缓存声明接入）

- 新增 `FieldRule`：字段级 min/max、enum、pattern、minLength/maxLength 校验规则；`ModelDef`/`ExecutionPlan` 携带规则（保留旧构造兼容）。
- `CrudEngine` 写入前执行规则校验，并接入 `CachePort`：模型 `cacheTtlSec > 0` 时按 ID 读缓存、创建/删除失效缓存、缓存异常降级直连存储。
- 新增 `ModelConfigLoader`：JSON 声明式模型配置（字段/规则/缓存 TTL）解析与校验；`HyperFlowApplication` 支持 `withModelConfig(Path)` / `withModelConfigJson(String)` / `withCache(CachePort)`。
- 新增 `FieldRuleTest`(3)、`CrudEngineRulesCacheTest`(3)、`StageYModelConfigTest`(3)；默认 213 项 / Profile 234 项测试全绿。

## 补齐阶段 Z（2027-01-01 · 部署闭环、安全基线与快速开始）

- 修正 K8s/Helm 探针路径为 `/health/ready`、`/health/live`；新增多阶段 `Dockerfile`、`.dockerignore` 与 `scripts/build-runnable-jar.sh`（零依赖单 jar）。
- 新增 `ProdConfigLoader`、`SimpleJdbcDataSource` 与 `ProdHyperFlowServer.main`：生产配置 JSON 化启动（shards/redis/nacos/event/shenYu），保留 fail-closed 探针。
- 新增 `StaticTokenVerifier`；`HyperFlowServer` 支持 `HYPERFLOW_API_TOKEN` 环境变量启用令牌认证（及 `start` 可选 TokenVerifier 重载）。
- 新增 `docs/GETTING_STARTED.md`、可运行示例 `examples/quickstart/` 与 `deploy/production-config.example.json`。
- 新增 `StaticTokenVerifierTest`(1)、`ProdConfigLoaderTest`(2)；默认 214 项 / Profile 237 项测试全绿。

## 阶段 AA（2027-01-01 · 安全评估与身份伪造高危修复）

- 新增 `逻辑文档/20270101_安全评估报告.md`（高危 1 / 中危 3 / 低危 3）。
- 修复高危 H1：`TokenVerifier.verify()` 返回的 Identity 现为 BizContext 唯一身份来源，启用认证时忽略客户端伪造的 X-User-Id/X-Tenant-Id/X-Data-Perm/X-Column-Perm/X-Roles/X-Env；CrudHttpAdapter 与 HyperFlowApplication 同步修复。
- 新增 `StageAAIdentityBindingTest`：伪造身份头不得绕过行/租户隔离。
- 默认构建 215 项全绿。

## 补齐阶段 AB（2027-01-01 · 非主键唯一约束与一对多关系）

- 新增 `RelationDef`（一对多关系元数据）；`ModelDef`/`ExecutionPlan`/`ModelValidator`/`ModelCompiler` 支持关系声明与校验；`ModelConfigLoader` 支持 JSON `relations` 与 `unique` 字段。
- `CrudEngine` 写入前校验非主键 `unique` 字段重复；新增 `findChildren` 按外键过滤子表并逐条执行权限与脱敏。
- `CrudHttpAdapter` 新增 `GET /api/{table}/{id}/{relation}` 端点（关系不存在 404）。
- 新增 `CrudUniqueAndRelationTest`(2)、`FieldRuleTest.relationsAreCompiledAndValidated`、`StageABUniqueRelationTest`(1)；默认 219 项全绿。

## 补齐阶段 AC（2027-01-01 · 元数据驱动管理界面）

- 新增 `web-admin/index.html` 单文件管理界面（零外部依赖）：由 `/openapi.json` 元数据驱动模型标签、字段表单、唯一/规则提示、CRUD、一对多关系钻取、令牌认证与治理端点面板。
- `OpenApiGenerator` 扩展输出 `x-table`/`x-primaryKey`/`x-unique`/`x-relations` 与字段规则元数据。
- `HyperFlowServer` 与 `HyperFlowApplication` 自动托管 `web-admin/` 到 `/admin/`。
- 新增 `StageACOpenApiMetadataTest`；默认 220 项全绿。

## 补齐阶段 AD（2027-01-01 · Maven Archetype 应用脚手架）

- 新增独立 `archetype/`（maven-archetype）：一键生成只含 models.json + BusinessHandler 的业务应用骨架。
- 实测 install → archetype:generate → compile → 启动运行全链路通过（动作/规则/唯一约束生效）。
- 根 11 模块基线与 220 项测试不变。

## 补齐阶段 AE（2027-01-01 · 服务器实测：安全 + P1/P2 + 真实协议联调）

- 部署 392K 单 jar 到 `XXX:18080`（令牌认证 + `/demo/` + `/admin/`），另起 18081 自定义模型演练实例。
- 安全门禁实测：无令牌 401、H1 伪造身份头无效、7 治理端点 200。
- 唯一约束/规则/一对多关系实测：400/201/400/关系查询 2 条子记录。
- `scripts/ProdProtocolDrill.java` 真实 RESP2/Nacos/ShenYu/Event 协议联调 9/9 通过。
- 200 并发提交 200/200 全 201、0 错误；归档 `逻辑文档/20270101_服务器实测报告_安全与P1P2.md`。

## 交付层闭环（2027-01-01 · `425acf5` · 目标达成）

- `HyperFlowApplication` 自动读取 `HYPERFLOW_API_TOKEN` / `HYPERFLOW_API_USER` / `HYPERFLOW_API_TENANT` 安全基线，业务代码零改动即受令牌保护；新增 `StageXApplicationTest.envTokenBaselineAppliesWithoutBusinessCodeChanges`。
- `examples/quickstart/QuickstartApp.java` 支持独立部署：优先读取工作目录 `models.json`，也可用第二参数指定路径；不再依赖仓库相对路径。
- 局域网服务器 `XXX` 建立 ED25519 SSH 免密密钥；18082 独立业务实例（jar + `models.json` + `BusinessHandler` 字节码）实机验收全部通过；更新 `逻辑文档/20270101_框架目标评估_只写业务即可部署.md`（目标达成度约 95%）与 `docs/GETTING_STARTED.md`。
- 默认构建 **221 项** / `-Pprod-adapters` **244 项**测试全绿，文档数字校验与许可证双扫描通过；积压的 9 个本地提交与本轮交付一并推送 `origin/main`。

## 补齐 AJ~AL · 存储下推、事务语义与多用户身份（2027-01-01）

- **阶段 AJ · 存储层查询下推**：`RecordStorePort.find(model, RecordQuery)` 下推契约；`FileRecordStore` 过滤字段惰性二级索引（数值与数值字符串归一化同键，写时增量维护、重启重建）；`JdbcRecordStore` 新增 `hf_index` 索引表并将等值过滤下推为 EXISTS 子查询；`RecordQuery.matches/sortComparator` 共享语义（引擎与三种存储同源，无漂移）；CrudEngine 对下推候选集逐条复核权限、分页在权限过滤后，并新增敏感字段等值过滤防护（需列级 all 权限）。
- **阶段 AK · 批量原子写**：`RecordOperation` + `RecordStorePort.batch` 全部成功或全部不生效——文件存储快照回滚（预检失败不动数据/持久化失败恢复缓存与版本），内存存储快照回滚，JDBC 单连接事务 commit/rollback；答题系统批量导入接入 batch（带降级回退）。
- **阶段 AL · 多用户身份目录**：`FileUserDirectory` JSON 用户文件（每用户独立令牌/租户/角色/权限），常量时间比较 + fail-closed；`HYPERFLOW_USERS_FILE` 自动接线，优先于单令牌基线，Server 与 Application 同源生效。
- 测试 236→**248 项**（新增 12 项），生产 Profile 259→**271 项**；SPI 接口 38→**39 个**；答题冒烟 27/27 通过（batch 导入路径实测），文档数字校验与 ArchUnit 红线全过。详见 [`逻辑文档/20270101_补齐AJ至AL_存储下推事务与多用户身份.md`](逻辑文档/20270101_补齐AJ至AL_存储下推事务与多用户身份.md)。

## 补齐 AF~AI · 答题实测反馈的框架补齐（2027-01-01）

- **阶段 AF · 受治理业务查询**：新增 `spi.data.RecordQuery/RecordQueryResult` 与 `adapters.business.BusinessGateway`（过滤/排序/分页，权限过滤先行），`CrudEngine.query` 与 MCP `CrudRecordQueryAdapter` 同步支持条件查询；`Running.gateway()` 暴露业务网关。
- **阶段 AG · 存储完整性**：存储入口 null 值字段级明确报错（`RecordChecks`，根治 `Map.copyOf` 裸 NPE）；`CrudEngine.create` 可空字段显式 null 视为缺省；`RecordStorePort` 新增 `versionOf/casUpdate` 乐观锁（文件存储版本号持久化为 `_v` 字段，重启可恢复），答题交卷改用 CAS 判分。
- **阶段 AH · 持久化序列器**：新增 `spi.data.SequencerPort` + `FileSequencer/InMemorySequencer`，`HyperFlowApplication` 自动装配；业务主键不再自管 AtomicLong + 重启扫描 maxId。
- **阶段 AI · 规则复用与结构化错误**：`PayloadValidator` + `BusinessGateway.validate` 复用 models.json 声明式规则；`/actions/*` 错误响应结构化为 `{"error":code,"detail":msg}`。
- 测试 221→**236 项**（新增 15 项），生产 Profile 244→**259 项**；SPI 接口 34→**38 个**；答题系统冒烟 27/27 通过，文档数字校验与 ArchUnit 红线全过。详见 [`逻辑文档/20270101_补齐AF至AI_答题实测反馈的框架补齐.md`](逻辑文档/20270101_补齐AF至AI_答题实测反馈的框架补齐.md)。

## 完整示例 · 在线答题系统（2027-01-01）

- 新增 `examples/quiz/`：`models.json`（`Question`/`Exam`/`Attempt` 三模型 + 字段规则/关系/敏感字段）+ `QuizApp.java`（纯业务动作：题库增改删/批量导入/组卷/发布关闭/开始恢复答题/交卷判分/结果/统计）+ 单文件 Web 界面 `index.html`（题库管理、试卷管理、限时答题、成绩与统计四页签）。
- 新增端到端冒烟 `smoke-test.sh` + `smoke_check.py`：27 项断言覆盖未认证 401、题库校验、答题不泄漏答案、进行中答卷恢复、空答 0 分、满分通过、幂等提交、统计、CRUD 敏感字段隐藏、一对多关系端点、关闭试卷不可再答；本地与局域网服务器实机均通过。

## 补齐阶段 AM~AN（2027-01-01 · 动态身份体系与查询语义合流）

- **阶段 AM · 动态身份**：新增 `PasswordHasher`（纯 JDK PBKDF2WithHmacSHA256，常量时间校验）；`FileUserDirectory` 支持可选 `passwordHash` 口令登录、mtime 热更新与不含令牌/哈希的用户摘要；`/auth/login`（公开）与 `/auth/users`（admin-only）随文件用户目录自动挂载（Server 与 Application 同源）；新增 RBAC 控制台 `web-admin/rbac.html`。
- **阶段 AN · 查询语义合流**：新增 `spi.data.RecordQueries.sortAndPage` 单源排序/分页与 `QueryGuard` 字段白名单（未知过滤/排序字段 400）；`CrudEngine.query` 收敛到单源实现，分页保持权限过滤后执行。
- 测试 248→**255 项**（新增 7 项），生产 Profile 271→**278 项**；详见 [`逻辑文档/20270101_第四轮评估_动态身份与查询合流.md`](逻辑文档/20270101_第四轮评估_动态身份与查询合流.md)。

## 补齐阶段 AO~AP（2027-01-01 · ORDER BY 真实下推与多副本集群形态）

- **阶段 AO**：`TypedJdbcRecordStore.find` 将等值过滤 + ORDER BY 下推为类型化列真实 SQL（数值/时间列真实序，过滤值按列类型归一化，未声明字段 fail-closed）；新增 `hf_record_version` 版本表与 `versionOf`/`casUpdate`（单连接事务 CAS，跨副本乐观锁，语义与 FileRecordStore 对齐）。分页保持权限过滤后执行（治理不搬家）。
- **阶段 AP**：新增 `scripts/ClusterReplicaDrill.java` 单机多副本集群形态验收——共享 HSQLDB 文件库双副本：读写可见、跨副本 CAS、并发写 101 条、ORDER BY 数值序下推、副本故障存活，**8/8 通过**。
- 测试：默认 255 项不变；生产 Profile 278→**279 项**（新增 `TypedJdbcQueryPushdownTest`）。详见 [`逻辑文档/20270101_第五轮评估_ORDER下推与多副本形态.md`](逻辑文档/20270101_第五轮评估_ORDER下推与多副本形态.md)。

## 修复 · 全仓通用缺陷审计与修复（2027-01-02）

- 新增 `逻辑文档/20270102_通用缺陷审计与修复.md`：归档跨实现契约与共性模式审计发现的 7 项通用缺陷（现象/根因/修复/回归），并列出已确认无共性缺陷的维度与剩余边界。
- 存储契约收敛：路由/装饰器存储透传 `versionOf`/`casUpdate`/`batch`；`JdbcRecordStore` 补齐 `hf_record_version` 乐观锁；抽取 `RecordKeyNormalizer` 统一数值/字符串/`null` 索引键归一化并消除大整数精度丢失；`InMemoryRecordStore.findById` 返回可写副本；跨分片 `batch` 显式拒绝而非静默部分提交。
- HTTP 与配置边界：`CrudHttpAdapter` 错误响应用 `JsonCodec.write` 转义；`PushConfigCenter`/`ConfigDriftDetector`/`PolicyAdvisor` 统一 null → 空集合，消除裸 NPE。
- 默认构建 268 项 / `-Pprod-adapters` 297 项测试全绿（新增 6 项回归），`INDEX.md`/`README.md` 数字基线同步。

## 文档 · 测试发现问题清单（2027-01-02）

- 新增 `逻辑文档/20270102_测试发现问题清单.md`：按「电商案例 8 项 / 框架内核 11 项 / 实机部署 5 项 / 待改进 4 项」归档测试中实际暴露的问题，逐项记录现象、根因、修复提交与回归保障；与权威不足清单分工（本文=已发现并处理，不足清单=尚未补齐的能力）。
- `INDEX.md` 同步收录。

## 示例 · 网络电商系统与不足清单收敛（2027-01-02）

- 新增 `examples/ecommerce/`：基于框架最新能力的 B2C 电商完整案例——`models.json`（Product/CartItem/Order/OrderItem 四模型，金额用分 LONG，声明式规则/唯一约束/敏感成本价/一对多关系/行级权限）、`users.json`（admin/alice/bob PBKDF2 动态身份）、`EcommerceApp.java`（23 个业务动作：商品/购物车/订单/管理统计）、`index.html`（登录 + 四页签单文件 Web UI）。
- 演示框架能力：`BusinessGateway` 受治理查询与声明式规则复用、`SequencerPort` 持久化主键、`RecordStorePort.batch` 原子结算、`casUpdate` 库存扣减与失败补偿（Saga 式）、`FileUserDirectory` PBKDF2 登录与登录审计、结构化错误响应。
- 新增端到端冒烟 `smoke-test.sh` + `smoke_check.py`：**53 项断言**全通过（`ECOMMERCE_SMOKE_OK`）。
- 文档整理：新增权威 `逻辑文档/20270102_不足清单与后续路线.md`（已销项归档 + 当前 P0/P1/P2 剩余项），综合评价与 INDEX 同步；README 增加电商案例入口。

## 补齐 AS~AU · 原子语义透传、身份运营面与传输安全（2027-01-02）

- **阶段 AS**：`TypedJdbcRecordStore` / `TypedJdbcCatalogStore` 实现批量原子写（跨模型单连接事务，全部成功或全部不生效；预检未知模型 fail-closed；版本表随事务回滚），AK 语义完整透传到类型化列存储。
- **阶段 AT**：`FileUserDirectory` 增 `createUser/removeUser/resetPassword`（随机令牌 + PBKDF2 哈希 + 原子落盘 + 热更新）；admin-only 用户管控端点 `POST/DELETE /auth/users`、`POST /auth/users/{id}/password`；`LoginRateLimiter` 登录失败窗口限流（429）、`LoginAuditLog` 登录审计（不含口令）与 `GET /auth/audit`。
- **阶段 AU**：`TlsContextLoader` + `HttpsServer` 内建 HTTPS（PKCS12/JKS，环境变量 `HYPERFLOW_TLS_KEYSTORE` / `_PASSWORD`）；`GlobalRateLimiter` 进程级令牌桶（429 + 探针/指标豁免 + `hyperflow_rate_limited_total`），环境变量 `HYPERFLOW_GLOBAL_RATE_LIMIT` 与 builder 双入口。
- 测试 258→**263 项**（新增 5 项），生产 Profile 284→**291 项**（新增 7 项：默认 5 + 生产模块 2）；文档数字校验与 ArchUnit/SpotBugs High/PMD/JaCoCo 70% 全过。详见 [`逻辑文档/20270102_补齐阶段AS至AU_原子语义身份运营与传输安全.md`](逻辑文档/20270102_补齐阶段AS至AU_原子语义身份运营与传输安全.md)。

## 补齐阶段 AQ~AR（2027-01-02 · 多模型类型化存储接入与存储监控服务）

- **阶段 AQ**：新增 `TypedJdbcCatalogStore` 多模型类型化列存储注册中心（register 链式注册，表名/模型名双路由，未知模型 fail-closed）；`ShardingRecordStore`/`ReadWriteSplittingStore` 新增 `find` 下推路由（广播合并全局重排 / 读节点路由，含回退语义）；`ProdHyperFlowServer` 分片节点升级接入位。
- **阶段 AR**：新增 `InstrumentedRecordStore` 存储监控装饰器（模型×操作 count/failures/avgMs）与 `renderPrometheus` 渲染；`/metrics` 在黄金四指标后附加存储指标段；`HyperFlowServer`/`HyperFlowApplication`/`ProdHyperFlowServer` 自动接线。
- 测试：默认 255→**258 项**，Profile 279→**284 项**；详见 [`逻辑文档/20270102_补齐阶段AQ至AR_多模型类型化存储与监控服务.md`](逻辑文档/20270102_补齐阶段AQ至AR_多模型类型化存储与监控服务.md)。

## 电商功能补全与框架全景测试（2027-01-02）

- 阶段 AV：电商 models.json 4→8 模型（新增 Review/Coupon/Address/Refund）、EcommerceApp 23→38 动作（评价/优惠券/地址簿/退款售后/订单地址与优惠券联动）、index.html 补齐 3 页签；严格保持纯业务零框架注解。
- 阶段 AW：新增 `framework_check.py`（54 项 / 8 大框架能力组，支持 --json）与 `concurrency_check.py`（多买家并发抢购）；`smoke_check.py` 53→87 项；`smoke-test.sh` 一键按干净实例依次运行三套件（独立数据目录 + 用户文件副本，互不污染）。
- 修复测试暴露的真实并发超卖缺陷 C1：`deductStock`/`restoreStock` 改为「先读版本、再读记录、最后 CAS」，24 抢 8 / 40 抢 12 均无超卖；加固 C2（用户文件副本 + http.client 直连绕开本地代理）。
- 详见 [`逻辑文档/20270102_电商功能补全与框架全景测试.md`](逻辑文档/20270102_电商功能补全与框架全景测试.md)。

## 电商生产化增强（2027-01-02 · 阶段 AV~AX）

- **阶段 AV · 多租户与运营角色**：`users.json` 扩至 6 用户（新增 `ops` 运营角色 `data:all` 无 `columns:all`、第二租户 `t2admin`/`t2buyer`）；成本价/联系电话改由列级 `columns:all` 决定可见；冒烟补多租户隔离与运营角色断言（101 项）。
- **阶段 AW · 订单生命周期生产化**：`Order` 增 `tracking_no` 物流单号；`order.ship` 支持 `trackingNo`；新增 `order.closeExpired` 超时未支付自动关单释放库存（`maxAgeSeconds` 默认 1800）；`order.myOrders` 支持 `status` 筛选与 `pageNo/pageSize` 分页；框架验收补幂等重放组（X-Request-Id 重复下单/重复支付不重复扣库存，59 项）。
- **阶段 AX · 生产运维与重启持久化**：新增 `production_check.py`（登录失败限流 429 + 审计、用户管控增删改密生命周期、并发重复支付幂等、`/metrics` 存储指标段，24 项）；`smoke-test.sh` 扩为 5 组（新增 `production` 与 `restart` 两段式重启持久化校验 9 项：商品/订单/库存/动态用户持久化 + 序列器不回退）；修复电商 `ShopService` 直接持有未包装存储导致动作链路无存储监控的接线缺口（统一 `InstrumentedRecordStore`）。
- 实测：115 业务 + 59 框架 + 24 并发 + 24 生产运维 + 9 重启持久化全部通过（`ECOMMERCE_ALL_SUITES_OK`）。详见 [`逻辑文档/20270102_电商生产化增强_阶段AV至AX.md`](逻辑文档/20270102_电商生产化增强_阶段AV至AX.md)。

## 答题系统完善（2027-01-02 · 阶段 BA~BC）

- **阶段 BA · 动态身份与角色分级**：新增 `examples/quiz/users.json`（PBKDF2 用户目录：admin/teacher/assistant/alice/bob + 第二租户 t2admin/t2student）；`QuizApp` 接入 `FileUserDirectory` 与 `InstrumentedRecordStore`；教职（`data:all`）管理题库/试卷/统计，学生仅答题与本人记录；`question.list` 按 `columns:all` 控制敏感答案可见性（助教/学生无答案）；新增 `exam.list`（学生仅见已发布且不含题目ID）；前端支持口令登录与角色化页签；冒烟扩至 62 项。
- **阶段 BB · 功能补全**：`Exam` 增 `max_attempts`（重考次数限制）；新增 `exam.saveDraft` 草稿自动保存与恢复（CAS、超时置 EXPIRED）、`exam.wrongBook` 错题本（错误次数/正确答案/解析/最近错误时间）、`exam.ranking` 成绩排行榜；`exam.myAttempts` 支持 `status` 筛选与分页；前端补齐草稿自动保存与恢复、错题本、排行榜、最大次数输入；冒烟扩至 81 项。
- **阶段 BC · 测试套件与并发加固**：`exam.start` 增加每（租户+用户+试卷）互斥锁防并发重复建卷与绕过次数上限；新增 `framework_check.py`（56 项/9 组，含 H1 防伪造头、列级脱敏、批量原子写、可观测性、X-Request-Id 幂等重放）、`concurrency_check.py`（9 项：并发开考互斥/并发交卷一致/12 学生并发/限次并发）、`production_check.py`（25 项 + 重启持久化两段式 7 项）；`smoke-test.sh` 扩为 5 组套。实测 `QUIZ_ALL_SUITES_OK`。详见 [`逻辑文档/20270102_答题系统完善_阶段BA至BC.md`](逻辑文档/20270102_答题系统完善_阶段BA至BC.md)。
