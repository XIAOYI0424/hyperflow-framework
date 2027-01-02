# 快速开始：只写业务模型与业务动作，即可运行与部署

HyperFlow 的目标是：**业务开发者只交付「模型声明」与「业务动作（纯业务逻辑）」，框架负责 CRUD、权限、脱敏、稳定性管道、指标、探针、优雅停机与部署**。本指南给出最小可运行路径（约 5 分钟）；系统性查阅请见完整 [`使用手册 MANUAL.md`](MANUAL.md)。

## 1. 前置条件

- JDK 21（运行只需 JRE 21）
- Maven 3.9+（仅构建时需要；运行可只用 `dist/hyperflow-demo.jar`）

## 2. 声明业务模型（JSON 配置）

在 `examples/quickstart/models.json` 已给出完整示例：

```json
{
  "models": [
    {
      "name": "Product", "version": 1, "tenantScoped": true,
      "dataPermField": "owner_user_id", "cacheTtlSec": 30,
      "fields": [
        {"name": "id", "type": "LONG", "primaryKey": true},
        {"name": "tenant_id", "type": "STRING", "required": true},
        {"name": "owner_user_id", "type": "STRING", "required": true},
        {"name": "name", "type": "STRING", "required": true, "label": "商品名"},
        {"name": "price", "type": "DECIMAL", "required": true},
        {"name": "status", "type": "STRING"},
        {"name": "note", "type": "STRING", "sensitive": true}
      ],
      "rules": [
        {"field": "price", "min": 0.01, "max": 100000},
        {"field": "status", "enum": ["PENDING", "PAID"]},
        {"field": "name", "minLength": 2, "maxLength": 64, "pattern": "^[a-zA-Z0-9 _-]+$"}
      ]
    }
  ]
}
```

字段属性：`type`（`LONG/STRING/DECIMAL/BOOLEAN/DATETIME`）、`primaryKey/pk`、`required`、`nullable`、`indexed/index`、`unique`、`sensitive`、`label`。
规则属性：`min/max`（仅数值字段）、`enum`、`pattern`、`minLength/maxLength`（仅字符串字段）。也可直接用 Java 代码 `new ModelDef(...).withFieldRule(...)` 声明。

## 3. 编写业务动作（纯业务代码）

业务动作实现 `BusinessHandler`，无任何框架注解、无基础设施代码；命令可以是 `JsonCommand`（通用 JSON 命令）或自定义强类型 `Command`（配解码器）：

```java
import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

public final class QuickstartApp {
    public record RenameProduct(long id, String name) implements Command {}

    public static void main(String[] args) throws Exception {
        BusinessHandler<JsonCommand, Map<String, Object>> health = (cmd, ctx) -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("tenant", ctx.tenantId());
            out.put("user", ctx.userId());
            out.put("echo", cmd.string("echo"));
            return out;
        };
        BusinessHandler<RenameProduct, Map<String, Object>> rename = (cmd, ctx) ->
                Map.of("id", cmd.id(), "renamedTo", cmd.name());

        HyperFlowApplication.builder()
                .withModelConfig(Path.of("examples/quickstart/models.json"))
                .withFileStore(Path.of("data/quickstart"))
                .withAction("product.health", health)
                .withAction("product.rename", rename,
                        json -> new RenameProduct(json.requiredLong("id"), json.requiredString("name")))
                .start(8080);
    }
}
```

完整可运行示例见 `examples/quickstart/QuickstartApp.java`。

## 4. 构建与运行

```bash
# 构建并运行全部测试（含 ArchUnit 架构红线）
mvn -B verify

# 生成可运行单 jar（零第三方运行时依赖）
bash scripts/build-runnable-jar.sh       # 产物 dist/hyperflow-demo.jar

# 运行通用示例服务（内嵌测试页 /demo/，自动托管 web-demo）
java -jar dist/hyperflow-demo.jar 8080 data/hyperflow web-demo

# 运行快速开始示例（业务模型 JSON + 业务动作）
java -cp dist/hyperflow-demo.jar examples/quickstart/QuickstartApp.java 8080

# 独立部署：只需 jar + models.json + 业务类字节码（无需框架源码/仓库目录）
export HYPERFLOW_API_TOKEN=<your-token> HYPERFLOW_API_USER=alice HYPERFLOW_API_TENANT=t1
java -cp hyperflow-demo.jar:. QuickstartApp 8080 models.json
```

调用示例（生产推荐设置 `HYPERFLOW_API_TOKEN`，Identity 为唯一身份来源，客户端伪造身份/权限头无效）：

```bash
BASE=http://127.0.0.1:8080
H=(-H "Authorization: Bearer <your-token>")

# 自动 CRUD（自带校验、权限、脱敏、稳定性管道）
curl -X POST $BASE/api/t_product "${H[@]}" -H "Content-Type: application/json" \
     -d '{"id":1,"owner_user_id":"alice","name":"phone","price":99.5,"status":"PAID"}'   # 201
curl $BASE/api/t_product/1 "${H[@]}"                                                    # 200

# 业务动作（经同一稳定性管道执行：超时/舱壁/追踪/幂等/审计）
curl -X POST $BASE/actions/product.health "${H[@]}" -H "Content-Type: application/json" -d '{"echo":"hi"}'
curl -X POST $BASE/actions/product.rename "${H[@]}" -H "Content-Type: application/json" -d '{"id":1,"name":"new-name"}'
```

> 仅在本地无认证测试环境才使用 `X-Tenant-Id/X-User-Id/X-Data-Perm/X-Column-Perm` 请求头注入上下文；未设置 `HYPERFLOW_API_TOKEN` 时生效，启用认证后这些头一律被忽略。

## 5. 框架自动提供的能力

| 能力 | 说明 |
|---|---|
| CRUD + OpenAPI | `/api/<table>`（POST/GET/GET by id/DELETE）、`/openapi.json` |
| 多租户与权限 | `tenantScoped` 自动注入 `tenant_id`；`X-Data-Perm`（`self/tenant/all`）行级过滤；`X-Column-Perm` 列级过滤 + `sensitive` 脱敏 |
| 字段校验 | 必填/类型/未知字段 + 声明式规则（min/max、enum、pattern、长度） |
| 缓存 | 模型 `cacheTtlSec > 0` 且注入 `CachePort` 时按 ID 读缓存、写失效、异常降级 |
| 稳定性管道 | 超时、租户舱壁、追踪、幂等（`X-Request-Id`）、审计（可用 `withStages` 自定义） |
| 可观测与运维 | `/metrics`（Prometheus 文本）、`/health/live`、`/health/ready`、优雅停机 drain |
| 安全基线 | `withTokenVerifier(...)`；`HyperFlowServer` 与 `HyperFlowApplication` 均自动读取环境变量启用认证（优先级：`HYPERFLOW_USERS_FILE` 多用户目录 > `HYPERFLOW_API_TOKEN` 单令牌），并可用 `HYPERFLOW_API_USER/TENANT` 指定固定身份；启用认证时客户端身份/权限头一律忽略 |
| 传输与流量 | 内建 HTTPS（`HYPERFLOW_TLS_KEYSTORE` / `HYPERFLOW_TLS_KEYSTORE_PASSWORD`，PKCS12/JKS）、进程级全局限流（`HYPERFLOW_GLOBAL_RATE_LIMIT=QPS`，探针/指标豁免）；也可 builder 方式 `withTls` / `withGlobalRateLimit` |
| 动态身份 | 文件用户目录 + PBKDF2 口令登录 `/auth/login`（失败窗口限流 429 + 审计 `/auth/audit`）、admin-only 用户管控 `/auth/users`（改密/删除） |
| 跨域 / 静态页 | `withCors("*")`、`withStaticSite("/demo/", dir)`（同源托管静态页） |

## 6. 安全基线（生产必读）

- 测试环境可不设认证；**生产环境必须启用认证**：单实例可用 `HYPERFLOW_API_TOKEN`（`Authorization: Bearer <token>`），多用户多租户用 `HYPERFLOW_USERS_FILE` 指向 JSON 用户目录（每用户独立令牌/租户/角色/权限）。
- 启用认证后，`TokenVerifier.verify()` 返回的 `Identity` 是唯一身份来源：服务端忽略客户端 `X-User-Id/X-Tenant-Id/X-Data-Perm/X-Column-Perm/X-Roles` 等头，防止伪造越权；未启用认证时这些头才用于网关/测试上下文注入。
- 用户目录支持 PBKDF2 口令登录（`POST /auth/login`，失败窗口限流 429）、admin-only 用户管控（`GET/POST /auth/users`、`DELETE /auth/users/{id}`、`POST /auth/users/{id}/password`）与登录审计（`GET /auth/audit`，不记录口令）；文件 mtime 热更新，修改用户文件无需重启。
- 生产建议开启内建 HTTPS（`HYPERFLOW_TLS_KEYSTORE` + `HYPERFLOW_TLS_KEYSTORE_PASSWORD`）与全局限流（`HYPERFLOW_GLOBAL_RATE_LIMIT`），并配合 `withAccessControl(...)`（默认拒绝策略）；仍建议前置反代做 TLS 终止与 WAF。
- 测试后及时收回暴露端口与 CORS `*`。

### 6.1 用户目录示例（JSON）

```json
{
  "users": [
    {"token": "tok-admin", "userId": "admin", "tenantId": "t1",
     "roles": ["admin"], "permissions": ["data:all", "columns:all"],
     "passwordHash": "pbkdf2-sha256:120000:<salt>:<hash>"}
  ]
}
```

`passwordHash` 由 `PasswordHasher.hash(password)` 生成；也可通过 admin 令牌调用 `POST /auth/users` 创建用户并获取一次性令牌。

## 7. 生产部署

### 7.1 配置化生产启动（8 端口真实适配器）

示例配置见 `deploy/production-config.example.json`：
`shards`（JDBC 分片）/ `redis` / `nacos` / `event` / `shenYu`，由 `ProdConfigLoader` 解析为 `ProdRuntimeConfig`，启动前仍执行 fail-closed 探针门禁：

```bash
# 构建并包含生产适配器类到单 jar
mvn -B -DskipTests package -Pprod-adapters
bash scripts/build-runnable-jar.sh

java -cp dist/hyperflow-demo.jar \
  io.github.xiaoyi0424.hyperflow.adapters.prod.ProdHyperFlowServer \
  deploy/production-config.example.json 8080
```

> 生产方案需真实 Redis / Nacos / ShenYu / MySQL（或 HSQLDB）实例；`SimpleJdbcDataSource` 为轻量 JDBC URL 数据源，生产可替换为连接池。

### 7.2 容器与 Kubernetes

```bash
docker build -t hyperflow:0.1.0 .
docker run -p 8080:8080 -e HYPERFLOW_API_TOKEN=<token> -e JAVA_HEAP=256m hyperflow:0.1.0
```

- `deploy/k8s/deployment.yaml` 与 Helm Chart（`deploy/helm/hyperflow`）探针已统一为 `/health/ready`（readiness）与 `/health/live`（liveness），配合优雅停机 drain（`preStop` + `terminationGracePeriodSeconds`）。
- 镜像默认托管 `web-demo` 测试页到 `/demo/`，并支持环境变量 `PORT`、`JAVA_HEAP`、`HYPERFLOW_API_TOKEN`。

## 8. 常见问题

- **端口/数据目录**：`HyperFlowServer 8080 data/hyperflow web-demo`（第 3 个参数为页面目录，可省略）；`HyperFlowApplication.builder().withFileStore(...)`。
- **想用自定义 Token/JWT/RBAC**：实现 `TokenVerifier` 并 `withTokenVerifier(...)`；测试可用 `StaticTokenVerifier`；生产可用 `UnifiedTokenVerifier`（HS256/RS256/JWKS）。
- **模型要用 YAML/别的结构**：当前配置加载器读 JSON（零第三方依赖）；若需 YAML 可在宿主侧自行解析后用 `withModelConfigJson(json)` 传入。
- **模型升级/关系字段**：已支持非主键唯一约束、一对多关系（`GET /api/{table}/{id}/{relation}`）、字段规则、脱敏与管理界面 `/admin/`；评估与补齐记录见 `逻辑文档/20270101_框架目标评估_只写业务即可部署.md`。
