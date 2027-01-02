# HyperFlow Framework 使用手册

> 一站式操作手册：**从零开发业务 → 配置身份与权限 → 选择存储 → 上线部署 → 运维排障**。
> 适用版本：默认构建 268 项 / `-Pprod-adapters` 297 项测试全绿（11 模块、40 个 SPI、8 个生产端口、13 条 ArchUnit 红线）。
> 第一次接触建议先读 [`GETTING_STARTED.md`](GETTING_STARTED.md)（5 分钟跑通），本手册用于系统性查阅。

## 目录 · 按角色阅读

| 角色 | 建议章节 | 配套文档 |
|---|---|---|
| 业务开发 | §2 快速上手、§3 模型声明、§4 业务动作、§5 HTTP 契约 | [`examples/quickstart`](../examples/quickstart)、[`examples/ecommerce/README.md`](../examples/ecommerce/README.md) |
| 架构 / 扩展 | §3 模型、§7 存储选型、§8 治理与扩展、§11 文档地图 | [`PLUGIN_GUIDE.md`](PLUGIN_GUIDE.md)、[`MCP_CONTRACT.md`](MCP_CONTRACT.md) |
| 运维 / SRE | §6 安全、§9 部署、§10 验收与排障 | [`SLO.md`](SLO.md)、[`ERROR_BUDGET_RUNBOOK.md`](ERROR_BUDGET_RUNBOOK.md)、[`OPERATIONS_DRILL.md`](OPERATIONS_DRILL.md) |

---

## 1. 环境与安装

| 项 | 要求 | 说明 |
|---|---|---|
| JDK | 21 | **运行只需 JRE 21**；服务器无需 `javac` 即可部署已编译业务类 |
| Maven | 3.9+ | 仅构建/测试需要；第三方 compile 依赖为 **0** |
| 静态资源 | 可选 | `web-admin`（管理界面）、`web-demo`（测试页）随单 jar 打包 |

```bash
# 构建 + 全部测试（含 ArchUnit 红线、SpotBugs High、PMD、JaCoCo ≥70%）
mvn -B verify
mvn -B verify -Pprod-adapters          # 可选生产适配器 Profile

# 打包可运行单 jar（产物 dist/hyperflow-demo.jar）
mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh

# 一键生成新项目骨架（Maven Archetype）
mvn -B install -DskipTests && mvn -f archetype/pom.xml install
mvn archetype:generate \
  -DarchetypeGroupId=io.github.xiaoyi0424.hyperflow \
  -DarchetypeArtifactId=hyperflow-app-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DgroupId=com.example -DartifactId=my-app -Dversion=1.0-SNAPSHOT \
  -Dpackage=com.example -DinteractiveMode=false
```

---

## 2. 五分钟第一个应用

业务侧只需交付两样东西：**`models.json`（模型声明）** 与 **`BusinessHandler`（纯业务动作）**，零框架注解、零基础设施代码。

```java
import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import java.nio.file.Path;
import java.util.Map;

public final class MyApp {
    public static void main(String[] args) throws Exception {
        BusinessHandler<JsonCommand, Map<String, Object>> ping =
                (cmd, ctx) -> Map.of("ok", true, "tenant", ctx.tenantId(), "user", ctx.userId());
        HyperFlowApplication.builder()
                .withModelConfig(Path.of("models.json"))
                .withFileStore(Path.of("data/myapp"))
                .withAction("demo.ping", ping)
                .start(8080);
    }
}
```

```bash
javac --release 21 -cp dist/hyperflow-demo.jar -d classes MyApp.java
# Windows classpath 用 ';'；Linux/macOS 用 ':'
java -cp "dist/hyperflow-demo.jar;classes" MyApp 8080
```

```bash
# 调用（启用认证后改为 Bearer 令牌，见 §6）
curl -X POST http://127.0.0.1:8080/api/t_product -H "Content-Type: application/json" \
     -d '{"id":1,"owner_user_id":"alice","name":"phone","price":99.5}'
curl -X POST http://127.0.0.1:8080/actions/demo.ping -H "Content-Type: application/json" -d '{}'
curl http://127.0.0.1:8080/openapi.json
```

---

## 3. 模型声明规范（`models.json`）

模型经 `framework-metadata` 编译为版本化 `ExecutionPlan`（Fail-static：启动前校验），驱动自动 CRUD、校验、索引、权限与 DDL。

### 3.1 模型级属性

| 属性 | 含义 | 示例 |
|---|---|---|
| `name` | 模型名（逻辑名，表名自动 `t_` 前缀） | `"Product"` |
| `version` | 模型版本 | `1` |
| `tenantScoped` | 多租户隔离：自动注入并校验 `tenant_id` | `true` |
| `dataPermField` | 行级 `self` 权限比对字段 | `"owner_user_id"` |
| `cacheTtlSec` | `>0` 且注入 `CachePort` 时按 ID 读缓存、写失效 | `30` |
| `fields` | 字段列表 | 见 §3.2 |
| `rules` | 声明式字段校验规则 | 见 §3.3 |
| `relations` | 一对多关系，供 `GET /api/{table}/{id}/{relation}` 查询 | 见 §3.4 |

### 3.2 字段属性

| 属性 | 类型/取值 | 说明 |
|---|---|---|
| `name` | 字符串 | 字段名；`id` 通常为 `LONG` 主键 |
| `type` | `LONG` / `STRING` / `DECIMAL` / `BOOLEAN` / `DATETIME` | 决定 JSON 类型校验与类型化列 DDL |
| `primaryKey`（别名 `pk`） | boolean | 主键，每模型一个 |
| `required` / `nullable` | boolean | 必填 / 允许显式空值；**记录中禁止写入 `null` 值**，可空字段应省略或用空值表达 |
| `unique` | boolean | 唯一约束（非主键也可） |
| `indexed`（别名 `index`） | boolean | 二级索引（文件/JDBC 存储下推使用） |
| `sensitive` | boolean | 敏感字段：无 `columns:all` 权限时自动脱敏输出 |
| `label` | 字符串 | 中文标签，供 OpenAPI / 管理界面展示 |

> **金额建议**：以 `LONG` 存「分」避免浮点误差（如 `price_cents`），或者用 `DECIMAL`（`JsonCodec` 解析为 `BigDecimal`）。

### 3.3 校验规则（`rules`）

```json
"rules": [
  {"field": "price_cents", "min": 1, "max": 100000000},
  {"field": "status", "enum": ["ACTIVE", "OFF_SHELF"]},
  {"field": "sku", "minLength": 2, "maxLength": 40, "pattern": "^[A-Z0-9-]+$"}
]
```

`min/max` 仅数值字段；`minLength/maxLength/pattern` 仅字符串字段；`enum` 通用。未知字段默认 400 拒绝（查询白名单守卫）。

### 3.4 一对多关系（`relations`）

```json
"relations": [
  {"name": "reviews", "childModel": "Review", "childForeignKey": "product_id"}
]
```

访问 `GET /api/t_product/1/reviews` 返回经子模型权限过滤与投影后的记录。

完整多模型示例见 [`examples/ecommerce/models.json`](../examples/ecommerce/models.json)（8 模型、唯一约束、关系、敏感字段、索引）。

---

## 4. 业务动作开发

### 4.1 契约与命令

```java
@FunctionalInterface
public interface BusinessHandler<C extends Command, R> {
    R handle(C command, BizContext ctx) throws Exception;
}
```

- `JsonCommand`：通用 JSON 命令，提供 `requiredLong`、`requiredString`、`string`、`longValue` 等取值方法；
- 强类型 `Command`：自定义 record + 解码器 `Function<JsonCommand, C>`，通过 `.withAction(name, handler, decoder)` 注册；
- `BizContext`：包含 `tenantId()`、`userId()`、`roles()`、`permissions()`、`attributes()`（不可变 Map，禁止传 `null` 值）。

### 4.2 受治理的数据访问（`BusinessGateway`）

业务动作应通过注入的 `BusinessGateway` 访问数据，而非直接持有存储：

| 方法 | 用途 |
|---|---|
| `findById(model, id, ctx)` | 按权限读取单条（自动行级过滤 + 列级投影） |
| `list(model, ctx)` / `query(model, RecordQuery, ctx)` | 受治理列表 / 等值过滤 + 排序 + 分页 |
| `validate(model, payload)` | 复用声明式字段校验与规则 |
| `plan(model)` | 获取编译后的 `ExecutionPlan`（主键、字段、索引） |

写入/更新通过 `RecordStorePort`（`insert` / `update` / `delete` / `casUpdate` / `batch`）执行；所有存储实现均提供 `versionOf` 与 CAS 语义。

### 4.3 并发与事务范式

| 场景 | 推荐做法 | 原因 |
|---|---|---|
| 库存扣减 / 余额变更 | **先读版本 `versionOf` → 再读记录 → 最后 `casUpdate`**，失败重试或返回冲突 | 避免超卖；见电商 `deductStock` / 答题 `exam.start` |
| 多表原子写入（下单、结算） | `store.batch(List<RecordOperation>)` | 单连接事务，全成功或全回滚 |
| 失败补偿 | 记录实际扣减量 `{productId, quantity}`，在异常分支按实际值恢复 | 不可从商品快照推断被扣数量 |
| 防止重复提交 | 客户端带 `X-Request-Id`，动作侧做幂等键（按租户/用户命名空间隔离） | 管道幂等阶段 + 业务唯一约束双重保障 |
| 跨分片事务 | 避免；`ShardingRecordStore.batch` 对跨分片显式拒绝 | 单连接事务无法跨物理分片保证原子性 |

> 代码铁律：业务层仅允许依赖 `framework-domain` / `framework-spi`，`framework-governance` 的 13 条 ArchUnit 红线在 CI 强制。

---

## 5. HTTP API 契约

| 端点 | 方法与语义 |
|---|---|
| `POST /api/{table}` | 创建记录，成功 `201`；含校验、权限、脱敏、稳定性管道 |
| `GET /api/{table}` | 受治理列表，成功 `200` |
| `GET /api/{table}/{id}` | 按 ID 读取，不存在或无权 `400` / `404` |
| `DELETE /api/{table}/{id}` | 删除，成功 `204` |
| `GET /api/{table}/{id}/{relation}` | 一对多关系查询 |
| `POST /actions/{name}` | 业务动作（超时/舱壁/追踪/幂等/审计同一管道） |
| `POST /auth/login` | 口令登录，返回用户令牌；失败窗口限流 `429` |
| `GET/POST /auth/users`、`DELETE /auth/users/{id}`、`POST /auth/users/{id}/password`、`GET /auth/audit` | admin-only 用户管控与登录审计 |
| `/openapi.json` | OpenAPI 3 描述 |
| `/metrics` | Prometheus 文本（黄金四指标 + 存储指标 + 限流拒绝计数） |
| `/health/live`、`/health/ready` | Liveness / Readiness（优雅停机时 `/health/ready` 返回 `DRAINING`） |
| `/admin/`、`/demo/`、`/shop/` | 静态托管页面（由 builder 或示例声明） |

- 更新记录没有通用 `PUT`，请通过业务动作 + `update`/`casUpdate`/`batch` 完成，以保证业务规则与审计一致。
- 错误响应统一 JSON：`{"error":"CODE"}` 或 `{"error":"<message>"}`（已 JSON 转义）。`BizException` 映射：`STABILITY.TIMEOUT → 504`、`STABILITY.BULKHEAD_FULL → 429`、其他 → `400`；未捕获异常 → `500 {"error":"INTERNAL","detail":"<异常类名>"}`。

---

## 6. 身份、权限与安全基线

### 6.1 认证优先级与身份唯一来源

`HyperFlowServer` 与 `HyperFlowApplication` 自动读取环境变量：

| 环境变量 | 作用 |
|---|---|
| `HYPERFLOW_USERS_FILE` | 多用户目录 JSON（**优先级最高**），启用 PBKDF2 登录与角色权限 |
| `HYPERFLOW_API_TOKEN` | 单令牌基线：`Authorization: Bearer <token>` |
| `HYPERFLOW_API_USER` / `HYPERFLOW_API_TENANT` | 单令牌模式下的固定身份与租户 |
| `HYPERFLOW_TLS_KEYSTORE` / `HYPERFLOW_TLS_KEYSTORE_PASSWORD` | 内建 HTTPS（PKCS12/JKS） |
| `HYPERFLOW_GLOBAL_RATE_LIMIT` | 进程级全局限流 QPS（探针/指标豁免） |
| `HYPERFLOW_CORS` | 跨域允许的 Origin（默认不启用） |

**启用认证后，`TokenVerifier.verify()` 返回的 `Identity` 是唯一身份来源**：客户端发送的 `X-User-Id / X-Tenant-Id / X-Data-Perm / X-Column-Perm / X-Roles` 一律忽略（防 H1 身份伪造越权）。未启用认证时这些头仅用于本地测试/网关上下文注入。

### 6.2 用户目录与权限

```json
{
  "users": [
    {"token": "tok-admin", "userId": "admin", "tenantId": "t1",
     "roles": ["admin"], "permissions": ["data:all", "columns:all"],
     "passwordHash": "pbkdf2-sha256:120000:<salt>:<hash>"}
  ]
}
```

- `passwordHash` 由 `PasswordHasher.hash(password)` 生成；文件 mtime 热更新，改用户文件无需重启；
- 行级权限：`data:all`（全部）/ `data:tenant`（本租户）/ `data:self`（`dataPermField` 匹配当前用户）；
- 列级权限：`columns:all` 可见 `sensitive` 字段，否则自动脱敏；
- 登录失败窗口限流 `429`，登录审计不记录口令明文；admin 可增删用户与重置口令（新令牌仅返回一次）。

### 6.3 生产安全清单

- [ ] 必须启用认证（多用户用 `HYPERFLOW_USERS_FILE`，单实例用 `HYPERFLOW_API_TOKEN`）；
- [ ] 开启 HTTPS 与全局限流，并前置反向代理做 TLS 终止与 WAF；
- [ ] 关闭测试期 CORS `*`、收回暴露端口；
- [ ] 结合 `withAccessControl(...)`（默认拒绝策略）；
- [ ] 推送前执行 `bash scripts/check-sanitize.sh` 脱敏门禁（CI 强制）。

---

## 7. 存储与数据选型

所有实现 `RecordStorePort`（40 个 SPI 之一），提供 insert/findById/findAll/update/delete + `versionOf`/`casUpdate`/`find`（查询下推）/`batch`（原子批量写）。

| 实现 | 适用场景 | 持久化 | 版本/CAS | 批量原子写 |
|---|---|---|---|---|
| `InMemoryRecordStore` | 单测、临时演练 | 否 | 支持 | 支持（快照回滚） |
| `FileRecordStore` | 单机交付、无外部中间件 | 是（原子替换） | 支持（版本随重启恢复） | 支持 |
| `JdbcRecordStore` | 真实 JDBC 库、通用 JSON 负载 | 是（`hf_records`/`hf_index`/`hf_record_version`） | 支持 | 支持（单连接事务） |
| `TypedJdbcRecordStore` / `TypedJdbcCatalogStore` | 按 `ExecutionPlan` 类型化列、跨模型事务 | 是 | 支持 | 支持 |
| `ShardingRecordStore` | 按主键哈希分片 | 由分片决定 | 按分片路由 | 仅同分片；跨分片显式拒绝 |
| `ReadWriteSplittingStore` | 写主读从轮询 | 由节点决定 | 走主库 | 走主库 |
| `InstrumentedRecordStore` | 装饰器：模型×操作 count/failures/avgMs 并输出 `/metrics` | 取决于被包装存储 | 透传 | 透传 |

- 索引键归一化统一走 `RecordKeyNormalizer`：`10 / 10.0 / "10" / "10.0"` 收敛，`null → ""`，大整数不丢精度。
- 写入记录禁止 `null` 值：入口 `RecordChecks.requireNoNullValues` 给出字段名级 `IllegalArgumentException`，可空字段请省略。
- `findById` 返回可写副本，调用方修改不影响内部存储。

---

## 8. 稳定性、治理与扩展

- **稳定性管道**：`StabilityStage` 可编排超时、租户舱壁、令牌桶限流、三态熔断 + Fallback、幂等（`X-Request-Id`）、审计、Outbox、killSwitch 与策略热更新；`withStages(...)` 自定义，`withTimeoutSeconds(...)` 调整超时。
- **治理内核**（`framework-control`）：SLO 与错误预算门禁（`ErrorBudgetGate`）、成本归集与资源配额（`UsageMeter` / `ResourceQuotaManager` / `ChargebackCalculator`）、合规与安全扫描、发布编排与变更影响传播。详见 [`SLO.md`](SLO.md) 与 [`ERROR_BUDGET_RUNBOOK.md`](ERROR_BUDGET_RUNBOOK.md)。
- **可观测性**：`/metrics` 输出黄金四指标（流量/错误/延迟/饱和度）+ 存储指标段；`TraceRecorder` 链路追踪。
- **扩展方式**：40 个 SPI 覆盖认证、缓存、配置、事件总线、存储、序列器、稳定性阶段、插件、MCP 等；插件描述符、版本治理与类加载隔离见 [`PLUGIN_GUIDE.md`](PLUGIN_GUIDE.md)；AI/MCP 调用链与治理红线见 [`MCP_CONTRACT.md`](MCP_CONTRACT.md)。
- **生产适配器**（`-Pprod-adapters`）：Redis RESP、Nacos、ShenYu、HTTP 事件发布、类型化列 JDBC 分片，8 个端口映射见 [`PRODUCTION_ADAPTERS.md`](PRODUCTION_ADAPTERS.md)。

---

## 9. 部署与运维

### 9.1 单 jar 独立部署（最少依赖）

```bash
# 上传单 jar + javac --release 21 编译的业务 class + models.json / users.json / 静态页
export HYPERFLOW_USERS_FILE=users.json
export HYPERFLOW_TLS_KEYSTORE=keystore.p12 HYPERFLOW_TLS_KEYSTORE_PASSWORD=<pwd>
export HYPERFLOW_GLOBAL_RATE_LIMIT=200
java -Xmx256m -cp "hyperflow-demo.jar:classes" MyApp 8080 models.json data/myapp
```

Linux/macOS classpath 用 `:`，Windows 用 `;`；JRE 21 即可运行，无需仓库源码或 Maven。

### 9.2 容器与 Kubernetes

```bash
docker build -t hyperflow:0.1.0 .
docker run -p 8080:8080 -e HYPERFLOW_API_TOKEN=<token> -e JAVA_HEAP=256m hyperflow:0.1.0
```

- `deploy/k8s/deployment.yaml`、`deploy/helm/hyperflow`：readiness `/health/ready`、liveness `/health/live`，配合 `preStop` 与 `terminationGracePeriodSeconds` 优雅停机；
- 配置化生产启动（8 端口）：`java -cp dist/hyperflow-demo.jar io.github.xiaoyi0424.hyperflow.adapters.prod.ProdHyperFlowServer deploy/production-config.example.json 8080`，启动前执行 fail-closed 健康探针门禁；
- 故障注入、灰度回滚、PITR 演练见 [`OPERATIONS_DRILL.md`](OPERATIONS_DRILL.md)；值班处置见 [`ERROR_BUDGET_RUNBOOK.md`](ERROR_BUDGET_RUNBOOK.md)。

---

## 10. 验收与排障

### 10.1 一键验收

| 套件 | 命令 | 通过标志 |
|---|---|---|
| 框架单元 + 架构红线 | `mvn -B verify` / `mvn -B verify -Pprod-adapters` | BUILD SUCCESS |
| 文档数字一致性 | `bash scripts/check-test-counts.sh && bash scripts/check-project-numbers.sh` | 校验通过 |
| 脱敏门禁 | `bash scripts/check-sanitize.sh` | 脱敏门禁通过 |
| 电商案例 5 组 | `bash examples/ecommerce/smoke-test.sh` | `ECOMMERCE_ALL_SUITES_OK` |
| 答题案例 5 组 | `bash examples/quiz/smoke-test.sh` | `QUIZ_ALL_SUITES_OK` |

### 10.2 常见故障排查

| 现象 | 常见根因 | 处理 |
|---|---|---|
| 记录写入抛裸 NPE | 字段值为 `null`（`Map.copyOf` 拒绝 null） | 省略可空字段或填空值；入口改为 `RecordChecks` 字段级报错后按提示定位字段 |
| 查询索引命中 0 条 | 过滤值与索引键类型不一致（数值字符串/小数） | 确认 `RecordKeyNormalizer` 归一化；`10 / 10.0 / "10"` 等效 |
| CAS 总失败 | 版本号过期或记录被他人更新 | 先 `versionOf` 再读记录最后 `casUpdate`，冲突重试 |
| 权限被拒 / 字段被脱敏 | 未启用认证或缺少 `data:all` / `columns:all` | 检查 `HYPERFLOW_USERS_FILE` 中用户 `permissions`；启用认证后不再信任客户端权限头 |
| 批量写部分生效 | 跨分片 `batch` 或自行拆分事务 | 单分片内使用 `batch`；跨分片需业务拆分或分布式事务 |
| 登录 429 | 失败窗口限流触发 | 核对口令；按用户名隔离，管理员不受普通用户失败影响 |
| 优雅停机期间请求失败 | 未配置 preStop / drain 窗口 | 检查 K8s `preStop` 与 `terminationGracePeriodSeconds`，观察 `/health/ready` 的 `DRAINING` |
| HTTPS 主机名校验失败 | 自签证书缺 SAN | 生成证书时加 `-ext SAN=dns:localhost,ip:127.0.0.1` |

---

## 11. 文档地图

| 层次 | 入口 | 内容 |
|---|---|---|
| 项目首页 | [`README.md`](../README.md) | 定位、架构、模块、快速开始、数字基线 |
| **使用手册** | **本文件 [`docs/MANUAL.md`](MANUAL.md)** | 开发 / 部署 / 运维 / 排障一站式查阅 |
| 5 分钟入门 | [`docs/GETTING_STARTED.md`](GETTING_STARTED.md) | 最小可运行路径与环境变量速查 |
| 契约与运维 | [`docs/`](.) | SLO、错误预算 Runbook、运维演练、插件、MCP、生产适配器 |
| 完整示例 | [`examples/ecommerce/README.md`](../examples/ecommerce/README.md)、[`examples/quiz/README.md`](../examples/quiz/README.md) | 两个真实业务系统的模型/动作/验收套件 |
| 设计 / 评估 / 阶段验收 | [`逻辑文档/INDEX.md`](../逻辑文档/INDEX.md) | 84 篇按时间归档的设计、验证与评估记录 |
| 变更日志 | [`CHANGELOG.md`](../CHANGELOG.md) | 按版本的变更与门禁基线 |

> 历史文档（阶段报告、历次评估）记录当时基线数字；**当前权威数字以 `README.md` 与 CI 校验脚本为准**。
