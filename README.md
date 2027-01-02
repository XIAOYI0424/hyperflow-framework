# HyperFlow Framework

> 通用高并发业务快速开发开源框架：**业务开发者只写纯业务逻辑，其余底座能力由框架完成**，并把稳定性作为第一优先级。

[![Java](https://img.shields.io/badge/Java-21-orange)](https://openjdk.org/projects/jdk/21/)
[![CI](https://github.com/XIAOYI0424/hyperflow-framework/actions/workflows/ci.yml/badge.svg)](https://github.com/XIAOYI0424/hyperflow-framework/actions/workflows/ci.yml)
[![Default Tests](https://img.shields.io/badge/default%20tests-268%20pass-brightgreen)](https://github.com/XIAOYI0424/hyperflow-framework/actions/workflows/ci.yml)
[![Prod Tests](https://img.shields.io/badge/prod%20tests-297%20pass-brightgreen)](https://github.com/XIAOYI0424/hyperflow-framework/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-green)](LICENSE)
[![Deps](https://img.shields.io/badge/third--party%20compile%20deps-0-informational)](#🧪-测试与质量门禁)

HyperFlow 是一个**纯 JDK 21、零第三方 compile 依赖**的业务底座：你只需交付「模型声明 `models.json`」与「纯业务动作 `BusinessHandler`」，框架自动提供 CRUD / REST / OpenAPI、多租户与行/列级权限、敏感字段脱敏、声明式校验、唯一约束与一对多关系、查询下推、批量原子写与 CAS 乐观锁、动态身份与登录限流审计、HTTPS 与全局限流、稳定性管道、可观测性与优雅停机。

- **使用手册（开发 / 部署 / 运维 / 排障）**：[`docs/MANUAL.md`](docs/MANUAL.md)
- 定位与设计：[`逻辑文档/20261229_通用高并发业务快速开发开源框架方案.md`](逻辑文档/20261229_通用高并发业务快速开发开源框架方案.md)
- 快速开始（5 分钟跑起来）：[`docs/GETTING_STARTED.md`](docs/GETTING_STARTED.md)
- 解耦与稳定性优先设计：[`逻辑文档/20261229_解耦与稳定性优先架构设计.md`](逻辑文档/20261229_解耦与稳定性优先架构设计.md)
- 逻辑文档总索引：[`逻辑文档/INDEX.md`](逻辑文档/INDEX.md)
- 版本升级日志：[`CHANGELOG.md`](CHANGELOG.md)

---

## ✨ 为什么是 HyperFlow

| 关注点 | 传统做法 | HyperFlow |
|---|---|---|
| 业务代码 | 框架注解 + 基础设施样板 | 纯 `BusinessHandler`，零注解、零容器依赖，可独立单测 |
| 权限与脱敏 | 到处手写 if-else | 声明式行级/列级权限 + `sensitive` 脱敏，自动注入 |
| 稳定性 | 每个接口重复写 | 超时/舱壁/限流/熔断/幂等/审计/Outbox 可编排 `StabilityStage` |
| 数据层 | 自己写 DAO + SQL | `models.json` 声明 → CRUD/分页/下推/索引/CAS/原子批写 |
| 身份 | 自己接登录系统 | PBKDF2 登录、热更新用户目录、RBAC 控制台、登录审计与限流 |
| 交付 | 自己写启动/探针/指标 | 单 jar + JRE 21 直接运行，自带 `/metrics`、`/health`、`/openapi.json` |
| 依赖 | 一堆三方包 | **零第三方 compile 依赖**，由 ArchUnit 在 CI 强制 |

---

## 🏗️ 架构总览

### 总体架构（全部模块与依赖方向）

```mermaid
flowchart TB
  subgraph S1["① 业务交付层 · 只写这里（零框架注解）"]
    direction LR
    BIZ["models.json + BusinessHandler&lt;C,R&gt;<br/>examples/ecommerce · examples/quiz · examples/quickstart · app-sample"]
  end

  subgraph S2["② 入口与适配层 · 端口实现"]
    direction LR
    AD_HTTP["framework-adapters / http<br/>HyperFlowApplication · HyperFlowServer · CrudHttpAdapter<br/>内建 TLS · 全局限流 · OpenAPI"]
    AD_AUTH["framework-adapters / auth<br/>FileUserDirectory · PBKDF2 · 登录限流与审计"]
    AD_STORE["framework-adapters / store<br/>File · InMemory · JDBC · Instrumented<br/>索引下推 · CAS · 批量原子写"]
    AD_EXT["framework-adapters / 其他<br/>cache · outbox · eventbus · sequencer<br/>shutdown · observability · tenant · config"]
    AD_PROD["framework-adapters-prod（可选 Profile）<br/>Redis RESP · Nacos · ShenYu · HTTP 事件<br/>类型化列 JDBC 分片 · 读写分离"]
    UI["web-admin · web-demo<br/>管理界面 / RBAC 控制台 / 测试页"]
  end

  subgraph S3["③ 执行编排与插件层"]
    direction LR
    ACT["framework-action<br/>CrudEngine · ActionRegistry · BusinessGateway<br/>QueryGuard · 工作流 · 受理/执行分离"]
    PLG["framework-plugins<br/>plugin-codegen · AI 交付流水线<br/>MCP Server / HTTP 传输"]
  end

  subgraph S4["④ 内核与治理层 · 纯 JDK 零第三方依赖"]
    direction LR
    META["framework-metadata<br/>模型编译 → ExecutionPlan（Fail-static）"]
    STAB["framework-stability<br/>稳定性管道 P0~P2<br/>超时/舱壁/限流/熔断/幂等/审计/Outbox"]
    CTRL["framework-control<br/>SLO · 错误预算 · 成本配额 · 安全合规<br/>发布编排 · 架构知识 · 混沌演练"]
    SPI["framework-spi<br/>40 个扩展点（依赖方向收敛点）"]
    DOM["framework-domain<br/>领域模型 · 命令 · BizContext · 结果/异常<br/>零依赖"]
  end

  subgraph S5["⑤ 质量门禁与交付运维"]
    direction LR
    GOV["framework-governance<br/>13 条 ArchUnit 红线（含负向验证）"]
    CI[".github/workflows/ci.yml<br/>双构建 · 文档数字/脱敏/许可证门禁"]
    DEP["deploy/ · Dockerfile · dist/hyperflow-demo.jar<br/>K8s / Helm · JRE 21 运行"]
  end

  %% 实线：编译期依赖方向（ArchUnit 强制单向指向内核）
  AD_HTTP --> ACT
  AD_HTTP --> AD_AUTH
  AD_HTTP --> UI
  AD_STORE --> SPI
  AD_EXT --> SPI
  AD_AUTH --> SPI
  AD_PROD --> SPI
  PLG --> META
  PLG --> SPI
  ACT --> META
  ACT --> STAB
  ACT --> SPI
  META --> SPI
  STAB --> SPI
  CTRL --> SPI
  SPI --> DOM

  %% 虚线：运行时装配 / 调用与门禁
  BIZ -.->|模型声明 + 业务类经启动器接入| AD_HTTP
  AD_HTTP -.->|HTTP 请求经稳定性管道| ACT
  ACT -.->|RecordStorePort| AD_STORE
  ACT -.->|可选生产端口| AD_PROD
  CI -.->|CI 门禁| GOV
  GOV -.->|静态校验全部模块| SPI
  DEP -.->|单 jar 交付| AD_HTTP

  style S1 fill:#eef6ff,stroke:#3b5bdb
  style S2 fill:#f0fff4,stroke:#2f9e44
  style S3 fill:#fff9e6,stroke:#e67700
  style S4 fill:#f4f6fb,stroke:#6b7688
  style S5 fill:#f8f0fc,stroke:#862e9c
```

> 实线 = 编译期依赖方向（ArchUnit 13 条红线强制单向指向内核）；虚线 = 运行时装配/调用与门禁；`framework-adapters-prod` 仅在 `-Pprod-adapters` 可选 Profile 下启用。

### 运行时请求与数据流

```mermaid
flowchart LR
  REQ["HTTP 请求<br/>Bearer 令牌 / X-Request-Id"] --> GATE["TLS · 全局限流 · 认证<br/>TokenVerifier / FileUserDirectory"]
  GATE --> PIPE["稳定性管道<br/>超时 · 舱壁 · 限流 · 熔断 · 幂等 · 审计"]
  PIPE --> ROUTE{"路由分发"}
  ROUTE -->|"/api/{table}"| CRUD["CrudEngine<br/>租户/行/列权限 · 规则校验 · 唯一约束<br/>下推候选逐条复核 · 敏感字段脱敏"]
  ROUTE -->|"/actions/{name}"| HANDLER["BusinessHandler 纯业务<br/>BusinessGateway 受治理查询/校验"]
  ROUTE -->|"/auth/*"| AUTH["口令登录 · 用户管控 · 登录审计"]
  CRUD --> STORE["RecordStorePort<br/>File / InMemory / JDBC / 类型化列<br/>分片 · 读写分离 · Instrumented"]
  HANDLER --> STORE
  STORE --> OBS["/metrics · /health/live · /health/ready<br/>优雅停机 drain"]
```

**依赖铁律**（ArchUnit 13 条红线强制，含负向验证）：`domain` 零第三方依赖；`spi` 只依赖 `domain`；`stability`/`metadata`/`control` 只依赖 `spi`/`domain`；`action` 可依赖 `spi`/`domain`/`stability`/`metadata`；`adapters` 负责装配实现并依赖内核；`plugins` 仅依赖 `spi`/`domain`/`metadata` 且 AI/MCP 必须经 `McpGovernance` 进入同一管道；模块无环，核心不得反向依赖 prod 适配器。

---

## 🧩 模块结构

| 模块 | 职责 | 依赖约束 |
|---|---|---|
| `framework-domain` | 纯领域模型、命令、上下文、端口接口、统一结果/异常 | 零第三方依赖 |
| `framework-spi` | `BusinessHandler`、`StabilityStage` 等全部扩展点 | 仅依赖 domain |
| `framework-stability` | 稳定性管道装配器与 P0~P2 阶段实现（超时/舱壁/限流/熔断/幂等/审计/Outbox） | 依赖 spi/domain |
| `framework-control` | 治理内核：SLO 错误预算/成本配额/安全合规/发布编排/架构知识/数据治理 | 依赖 spi/domain |
| `framework-metadata` | 元数据编译为版本化 `ExecutionPlan` | 依赖 spi |
| `framework-action` | 业务动作注册与管道装配（`CrudEngine`、业务动作） | 依赖 spi/stability |
| `framework-adapters` | Inbound / Outbound 适配器：HTTP、文件/内存/JDBC 存储、身份、可观测性 | 依赖 spi |
| `framework-adapters-prod` | 可选 `-Pprod-adapters`：Redis RESP、Nacos、ShenYu、类型化列 JDBC 分片 | 依赖 spi/adapters |
| `framework-plugins` | 可开关内置插件：`plugin-codegen`、`plugin-ai-mcp`（MCP Server + AI 交付流水线） | 依赖 spi/metadata |
| `app-sample` | 示例业务（订单） | 仅依赖 domain/spi |
| `framework-governance` | ArchUnit 架构红线校验 | 测试依赖全部模块 |

### 目录结构

```text
hyperflow-framework/
├── framework-domain/          # 纯领域层（零依赖）
├── framework-spi/             # 40 个 SPI 扩展点
├── framework-stability/       # 稳定性管道
├── framework-control/         # 治理内核（SLO/安全/发布/成本/架构）
├── framework-metadata/        # 元数据编译 → ExecutionPlan
├── framework-action/          # CrudEngine / 业务动作 / 工作流
├── framework-adapters/        # HTTP / 存储 / 身份 / 观测适配器
│   └── src/main/java/.../adapters/
│       ├── http/              # HyperFlowApplication / HyperFlowServer / CrudHttpAdapter
│       ├── store/             # File/InMemory/JdbcRecordStore + InstrumentedRecordStore
│       ├── auth/              # FileUserDirectory / PasswordHasher / AuthEndpoints
│       ├── business/          # BusinessGateway（受治理查询/校验）
│       ├── observability/     # METRICS / Trace / PrometheusTextExporter
│       ├── outbox/ cache/ eventbus/ gateway/ id/ mcp/ sequencer/ shutdown/ tenant/
│       └── production/        # 生产适配器契约
├── framework-adapters-prod/   #（-Pprod-adapters）Redis/Nacos/ShenYu/类型化列分片
├── framework-plugins/         # plugin-codegen / plugin-ai-mcp
├── app-sample/                # 示例业务
├── framework-governance/      # ArchUnit 红线（13 条）
├── examples/                  # quickstart / quiz / ecommerce 完整示例
├── web-admin/                 # 元数据驱动管理界面 + RBAC 控制台
├── web-demo/                  # 测试页与数据模拟器
├── archetype/                 # Maven Archetype 应用脚手架
├── deploy/                    # K8s / Helm / 生产适配器配置
├── docs/                      # 契约与运维文档
├── scripts/                   # 构建/校验/演练脚本
└── 逻辑文档/                  # 设计、评估与阶段验收报告（80+ 篇）
```

---

## ⚡ 快速开始

**前置条件**：JDK 21（运行只需 JRE 21）、Maven 3.9+（仅构建需要）。

```bash
# 1) 构建并运行全部测试（含 ArchUnit 红线）
mvn -B verify

# 2) 打包单 jar（含全部模块 + 管理界面）
mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh

# 3) 编译并启动示例应用（classpath 分隔符：Windows ';' / Linux·macOS ':'）
SEP=":"; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";" ;; esac
javac --release 21 -cp dist/hyperflow-demo.jar -d examples/quickstart/classes examples/quickstart/QuickstartApp.java
java -cp "dist/hyperflow-demo.jar${SEP}examples/quickstart/classes" QuickstartApp 8080
```

> 也可用单文件源启动：`java -cp dist/hyperflow-demo.jar examples/quickstart/QuickstartApp.java 8080`（无需预编译）。

**只写两样东西即可上线**：

1. `models.json` —— 模型字段、校验规则、唯一约束、一对多关系、敏感字段、索引与缓存声明；
2. `BusinessHandler` —— 纯业务动作（`POST /actions/{name}`），零框架注解、零基础设施代码。

也可以用脚手架一键生成骨架：

```bash
mvn -B install -DskipTests && mvn -f archetype/pom.xml install
mvn archetype:generate \
  -DarchetypeGroupId=io.github.xiaoyi0424.hyperflow \
  -DarchetypeArtifactId=hyperflow-app-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DgroupId=com.example -DartifactId=my-app -Dversion=1.0-SNAPSHOT \
  -Dpackage=com.example -DinteractiveMode=false
```

---

## 🎁 完整示例

| 示例 | 说明 | 自动化验证 |
|---|---|---|
| [`examples/quickstart`](examples/quickstart) | 最小可运行骨架（模型 + 业务动作） | — |
| [`examples/quiz`](examples/quiz/README.md) | 在线答题系统：题库/组卷/答题/判分/草稿/错题本/排行/统计/多租户/角色权限 | 81 项业务冒烟 + 56 项框架全景 + 并发一致性 + 25 项生产运维 + 重启持久化 |
| [`examples/ecommerce`](examples/ecommerce/README.md) | 网络电商系统：商品/购物车/下单/支付履约/评价/优惠券/地址/退款/多租户/运营角色/超时关单/分页/物流 | 115 项业务冒烟 + 59 项框架全景 + 高并发压测 + 24 项生产运维 + 重启持久化 |

两个完整示例均提供一键 5 组验收（各在干净实例与独立数据目录上运行，互不污染）。**先构建单 jar**（见快速开始第 2 步），再执行：

```bash
bash scripts/build-runnable-jar.sh      # 生成 dist/hyperflow-demo.jar（验收脚本前置依赖）
bash examples/ecommerce/smoke-test.sh   # 115 业务 + 59 框架 + 并发 + 24 生产运维 + 9 重启持久化
bash examples/quiz/smoke-test.sh        # 81 业务 + 56 框架 + 并发 + 25 生产运维 + 7 重启持久化
# => ECOMMERCE_ALL_SUITES_OK / QUIZ_ALL_SUITES_OK
```

---

## 🔐 安全与治理

- **身份**：`FileUserDirectory` 文件用户目录（每用户独立令牌/租户/角色/权限）+ PBKDF2 口令登录（`/auth/login`）+ 用户文件 mtime 热更新；管理员可增删用户与改密；登录失败窗口限流（429）与登录审计（不含口令）。
- **权限**：行级（`data:all/self/tenant`）与列级（`columns:all`）权限在运行时注入；`sensitive` 字段按列级自动脱敏；认证启用时忽略客户端身份头（H1 已修复，防伪造越权）。
- **传输与限流**：`HYPERFLOW_TLS_KEYSTORE` 内建 HTTPS，`HYPERFLOW_GLOBAL_RATE_LIMIT` 全局限流；生产仍建议前置反向代理做 TLS 终止与 WAF。
- **数据**：查询白名单守卫（未知字段 400）、敏感字段过滤防护、下推候选逐条复核权限（治理不搬家）、批量原子写（全成功或全回滚）、CAS 乐观锁（先读版本再读记录最后 CAS）。

---

## 🧪 测试与质量门禁

```bash
mvn -B verify                        # 默认构建：268 项测试全绿 + ArchUnit 红线
mvn -B verify -Pprod-adapters        # 生产 Profile：297 项测试全绿
bash scripts/check-test-counts.sh    # 文档测试数一致性
bash scripts/check-project-numbers.sh # 模块/SPI/端口/红线/测试数一致性（含徽章数字）
bash scripts/check-sanitize.sh       # 脱敏门禁：内网 IP/SSH 端口/个人路径/私钥/真实令牌
```

> CI 状态见 [GitHub Actions 工作流](https://github.com/XIAOYI0424/hyperflow-framework/actions/workflows/ci.yml)（`main` 分支全绿）。

| 质量门禁 | 标准 |
|---|---|
| 测试 | 默认构建 **268 项全绿**；`-Pprod-adapters` 生产 Profile **297 项全绿**（电商 / 答题两套一键验收亦全绿） |
| 架构红线 | 13 条 ArchUnit 规则（含负向验证） |
| 静态分析 | SpotBugs High 零告警、PMD 门禁 |
| 覆盖率 | JaCoCo 行覆盖率 ≥ 70% |
| 许可证 | 双扫描：仅 MIT / Apache-2.0，禁止 AGPL/BSL/SUL |
| 脱敏 | 内网 IP / SSH 端口 / 个人路径 / 私钥 / 真实令牌零命中 |
| 依赖 | 第三方 compile 依赖 **0** |

---

## 🚀 生产部署

- 单 jar 即可运行：`java -cp hyperflow-demo.jar` + 模型/页面/用户配置；JRE 21 环境无需 `javac`。
- 可选 `-Pprod-adapters`：Redis RESP（`RedisCachePort`）、Nacos（`NacosPolicyPort`）、ShenYu 路由注册（`ShenYuRouteRegistrar`）、HTTP 事件发布（`HttpEventPublisher`）、类型化列 JDBC 分片（`TypedJdbcCatalogStore` + `ShardingRecordStore` + `ReadWriteSplittingStore`）。
- 部署清单：[`deploy/`](deploy)（K8s / Helm / 生产适配器配置）、[`docs/PRODUCTION_ADAPTERS.md`](docs/PRODUCTION_ADAPTERS.md)。
- 运维契约：[`docs/SLO.md`](docs/SLO.md)、[`docs/OPERATIONS_DRILL.md`](docs/OPERATIONS_DRILL.md)、[`docs/ERROR_BUDGET_RUNBOOK.md`](docs/ERROR_BUDGET_RUNBOOK.md)、[`docs/MCP_CONTRACT.md`](docs/MCP_CONTRACT.md)、[`docs/PLUGIN_GUIDE.md`](docs/PLUGIN_GUIDE.md)。

---

## 📊 项目数字基线

以下数字由 CI 通过 `scripts/check-test-counts.sh` 与 `scripts/check-project-numbers.sh` 自动校验，与源码保持一致：

- 默认启用 **11 个模块**（另有 1 个可选 `-Pprod-adapters` 生产模块）
- **40 个 SPI 接口**、**8 个生产端口**、**13 条 ArchUnit 架构校验规则**
- 默认构建共 268 项测试全绿（`-Pprod-adapters` 生产 Profile 下 297 项）

---

## 🗺️ 阶段进度

- [x] **阶段 0 · 工程地基与解耦规约**：多模块骨架、Domain 零依赖、核心 SPI、ArchUnit + CI、SLO 基线、许可证策略
- [x] **阶段 1 · MVP（核心）**：元数据引擎 + ExecutionPlan(Fail-static)、自动 CRUD/REST/OpenAPI、多租户与行/列级权限、P0 稳定性
- [x] **阶段 2 · 稳定性管道完整化**：令牌桶限流+预热、三态熔断+Fallback、幂等、审计、killSwitch、策略热更新、Outbox、可降级缓存、分页查询
- [x] **阶段 3 · 业务扩展能力**：领域事件总线、工作流引擎、受理/执行分离、JWT+RBAC、插件生命周期、高并发下单样例
- [x] **阶段 4 · 高并发底座**：Snowflake ID、多租户三模式隔离、网关灰度与回滚、配置中心 Push、优雅停机、黄金四指标、K8s/Helm
- [x] **阶段 5 · AI / MCP 一等公民**：`plugin-ai-mcp` 契约、需求→元数据→Handler 骨架、人工 review、策略辅助生成、底座治理
- [x] **阶段 6 · 生产生态适配**：HTTP MCP + JWT、LLM 适配与降级、插件版本治理、生产适配器契约与配置模型
- [x] **阶段 7 · 外部中间件适配**：`prod-adapters` Profile、8 端口描述符目录、fail-closed 健康装配、插件类加载隔离
- [x] **阶段 8 ~ 15 · 治理闭环**：错误预算门禁、混沌演练、发布自动化与弹性治理、可观测深化、数据治理与智能调优、架构演进与知识沉淀、多环境发布编排、安全加固与合规审计、成本治理与资源配额
- [x] **补齐阶段 A ~ AU**：`HyperFlowApplication` 通用启动器、文件/JDBC/类型化列存储、动态身份与运营面（登录限流/审计/用户管控）、TLS 与全局限流、查询下推与二级索引、批量原子写、监控装饰器与 `/metrics` 存储指标段、Maven Archetype、管理界面与 RBAC 控制台
- [ ] **下一步**：真实中间件实体与跨节点集群深度验收（Redis/Nacos/ShenYu/MySQL 实机压测与故障注入）、分布式共识与跨库分布式事务路线

> 生产级外部中间件实体（Redis / Nacos / ShenYu / MySQL / Prometheus+Grafana）与集群级压测、PITR 演练需真实环境；当前内核边界见各阶段报告。

---

## 📚 文档导航

- **使用手册（推荐入口）**：[`docs/MANUAL.md`](docs/MANUAL.md)
- 逻辑文档索引（84 篇）：[`逻辑文档/INDEX.md`](逻辑文档/INDEX.md)
- 快速开始：[`docs/GETTING_STARTED.md`](docs/GETTING_STARTED.md)
- 管理界面：[`web-admin/README.md`](web-admin/README.md) ｜ 测试页：[`web-demo/README.md`](web-demo/README.md) ｜ 脚手架：[`archetype/README.md`](archetype/README.md)
- 变更日志：[`CHANGELOG.md`](CHANGELOG.md)

---

## 🤝 贡献

1. 提交前运行 `mvn -B verify` 与 `-Pprod-adapters` 构建，确保测试与 ArchUnit 红线全绿；
2. 新能力须同步更新逻辑文档与 `CHANGELOG.md`；
3. 禁止引入破坏 `domain` 零依赖与模块依赖方向的三方包。

---

## 📄 许可证

[Apache License 2.0](LICENSE)。核心链路依赖仅限 MIT / Apache-2.0，禁止引入 AGPL / BSL / SUL 等有传染性或商用限制的依赖。
