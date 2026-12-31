# 2026-12-31 补齐阶段 C · framework-adapters 治理拆分

> 针对评估报告指出 `framework-adapters` 承载 59 个类 / 22 个包、内聚性下降的问题，本阶段把纯 JDK 治理内核迁出为独立模块 `framework-control`，`framework-adapters` 只保留 I/O 适配。

## 一、拆分结果

| 模块 | 职责 | 包含包 | 依赖约束（ArchUnit 强制） |
|---|---|---|---|
| `framework-control`（新） | 纯 JDK 治理内核 | `control.slo`（错误预算/燃烧率/灰度/准入/漂移/合规/演练/健康评分/容量校准）、`control.finops`（用量计量/配额/成本分摊/预算预警/报告）、`control.security`（敏感扫描/访问决策/密钥轮换/合规清单/事件追踪）、`control.release`（拓扑/编排/协调器/回滚计划/冲突检测/审计/影响传播）、`control.architecture`（规则巡检/依赖图/API 兼容/ADR/知识库）、`control.governance`（脱敏/保留/查询计划/自适应调优/容量预测）、`control.chaos`（FaultInjector）、`control.observability`（MetricsRegistry） | 仅可访问 SPI / Domain |
| `framework-adapters`（收敛） | Inbound/Outbound I/O 适配 | `auth`、`cache`、`config`、`eventbus`、`gateway`、`http`、`id`、`mcp`、`observability`（TraceRecorder/PrometheusTextExporter）、`outbox`、`production`、`shutdown`、`store`、`tenant` | 可访问 SPI/Domain/Stability/Metadata/Action/Control |

迁移文件：主代码 40 个、测试 9 个（`Stage8/9/11/12/13/14/15` 测试、`MetricsRegistryTest` 随内核迁入 control；`Stage10ObservabilityTest` 因同时测 adapters 可观测类保留在 adapters 并修正包名）。

## 二、红线与一致性调整

- 根 `pom.xml` 新增 `framework-control` 模块与 `dependencyManagement`（放在 `framework-stability` 之后、`framework-action` 之前，保证构建顺序）。
- `framework-adapters/pom.xml` 增加 `framework-control` 依赖；`framework-governance/pom.xml` 增加 control 测试依赖。
- `ArchitectureTest`：
  - 新增 `Control` 层，约束 `Control` 只能访问 `SPI`、`Domain`；
  - `Adapters` 层允许访问 `Control`；
  - `SPI` 不得依赖 `control`；AI/MCP 插件不得依赖 `control`（防止绕过治理）；
  - `governanceScannedExpectedModules` 断言更新为 `.control.slo/.governance/.architecture/.release/.security/.finops`。
- 全局包/导入迁移：`adapters.{slo,finops,security,release,architecture,governance}` → `control.*`；`adapters.observability.MetricsRegistry` → `control.observability.MetricsRegistry`；`adapters.chaos.FaultInjector` → `control.chaos.FaultInjector`。

## 三、验证

- 默认构建 `mvn -B verify`：165 项全绿（测试数不变，纯结构重构）。
- `-Pprod-adapters`：169 项全绿。
- ArchUnit 13 条红线（含新增 Control 层与插件禁依赖 control）全部通过；`framework-control` 仅依赖 `framework-spi`，保持零第三方 compile 依赖。

## 四、效果

- `framework-adapters` 包数由 22 降至 14，职责回归 I/O 适配；`framework-control` 成为独立、可复用的治理内核模块（可在不引入 HTTP/存储适配器的情况下单独使用）。
- 评估报告中"adapters 大杂烩"短板已修复。
