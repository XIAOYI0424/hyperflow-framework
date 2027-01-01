# HyperFlow 测试业务网页与大量数据提交模拟器

零第三方依赖、轻量、面向硬件一般的测试服务器设计。

```
web-demo/
├── index.html                     # 单文件测试控制台（无 CDN、无外部资源）
├── load/MassSubmitSimulator.java  # 大量数据提交模拟器（JDK 21 单文件，无需编译）
└── README.md
```

## 一、测试网页功能

`index.html` 是一个单文件控制台，直接调用 HyperFlow 框架 HTTP 接口：

| 区块 | 说明 |
|---|---|
| 1. 连接设置 | API 根地址、`X-Tenant-Id`、`X-User-Id`、`X-Data-Perm`、`X-Column-Perm`；本地 `localStorage` 记忆，可一键检查 `/health/live` 与 `/health/ready` |
| 2. 提交订单 | 表单提交 `POST /api/t_order`，展示响应（`internal_note` 按要求脱敏为 `******`） |
| 3. 订单列表 | `GET /api/t_order` 列表、关键字过滤、单条 `DELETE`、清空当前列表 |
| 4. 浏览器内批量提交 | 在页面里按「数量 / 并发 / 间隔」提交订单，实时显示成功/失败/平均延迟/P95/吞吐，可随时停止 |
| 5. 治理端点 | 一键查看 `/metrics`（含黄金四指标摘要）、`/compliance`、`/tuning`、`/query-plan`、`/audit/architecture`、`/adr`、`/knowledge`、`/openapi.json` |

页面默认 API 根地址：通过 `http(s)://` 打开时取 `location.origin`（同源），从磁盘直接打开时取 `http://127.0.0.1:8080`，均可手动修改并保存。

## 二、部署到测试服务器

### 方式 A（推荐，弱服务器最少依赖）：由 HyperFlow 框架同源托管

框架的 `HyperFlowServer` 支持把本目录直接挂到 `/demo/`，无需另装 Nginx/Node：

```bash
# 在工作目录（含 web-demo 文件夹）启动即可自动托管 /demo/
java -cp <classpath> io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer 8080 data/hyperflow

# 或显式指定页面目录（第 3 个参数）
java -cp <classpath> io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer 8080 data/hyperflow web-demo
```

浏览器访问：

```
http://<测试服务器IP>:8080/demo/
```

同源访问，无需 CORS，弱服务器没有额外进程/静态服务器开销。

### 方式 B：页面放在其他静态托管/本地打开

页面与 API 不同源时需开启框架 CORS（仅测试环境建议用 `*`，生产请指定具体 Origin）：

```bash
# 第 4 个参数为允许的 Origin
java -cp <classpath> ...HyperFlowServer 8080 data/hyperflow web-demo "*"
# 或环境变量 / 系统属性
HYPERFLOW_CORS="*" java ...
-Dhyperflow.cors="*" java ...
```

然后在页面「连接设置」里把 API 根地址填成 `http://<测试服务器IP>:8080`。

## 三、模拟大量数据提交

### 3.1 浏览器内轻量模拟（少量数据）

页面第 4 区块即可：默认 **数量 30 / 并发 2 / 间隔 30ms**，实时显示吞吐与 P95。弱硬件建议并发 ≤ 2~4、数量 ≤ 200。

### 3.2 命令行模拟器（大量数据，推荐）

JDK 21 可直接运行单文件源码，无需编译、无第三方依赖：

```bash
# 弱硬件保守参数（推荐先跑这个试探）
java web-demo/load/MassSubmitSimulator.java --base http://<测试服务器IP>:8080 --total 100 --concurrency 2 --delay-ms 50 --cleanup

# 逐步加压
java web-demo/load/MassSubmitSimulator.java --base http://<测试服务器IP>:8080 --total 500 --concurrency 4 --delay-ms 20 --batch-size 50 --batch-pause-ms 500

# 只读列表压测（不写数据）
java web-demo/load/MassSubmitSimulator.java --base http://<测试服务器IP>:8080 --mode list --total 200 --concurrency 2

# 混合模式（80% 创建 + 20% 列表）
java web-demo/load/MassSubmitSimulator.java --base http://<测试服务器IP>:8080 --mode mixed --total 300 --concurrency 2
```

**弱硬件保护机制（默认开启）**：

- 默认 **并发 2 / 总量 200 / 每请求间隔 20ms / 每 50 条停顿 300ms**，避免瞬时压垮；
- 启动前先做 `/health/live` 与 `/health/ready` 检查，不可达直接退出；
- 遇到 `429 / 500 / 503 / 504 / 网络异常` 自动指数退避重试（默认 3 次）；
- `--cleanup` 结束时按序删除本次写入的订单，保护弱服务器磁盘与查询；
- 如端口或参数有误会给出清晰错误并 `--help` 说明；
- 默认 `--user loadtest` 且 `owner_user_id` 与之一致，配合默认 `--data-perm self` 可正常查询自己的数据。

**输出示例**：

```
总量=100  成功=100  失败=0  耗时=2.41s  吞吐=41.5 req/s
延迟 ms: avg=45.2  p50=45.2  p95=81.3  p99=120.4  max=138.7
```

## 四、接口速查（HyperFlowServer 默认提供）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health/live`、`/health/ready` | 存活 / 就绪探针 |
| POST | `/api/t_order` | 创建订单（`id`、`owner_user_id`、`amount` 必填；`status`、`internal_note` 可选） |
| GET | `/api/t_order`、`/api/t_order/{id}` | 列表 / 单条（受 `X-Data-Perm` 行级权限过滤） |
| DELETE | `/api/t_order/{id}` | 删除 |
| GET | `/metrics` | Prometheus 文本指标（`hyperflow_traffic` 等） |
| GET | `/openapi.json` | 模型 OpenAPI 描述 |
| GET | `/compliance`、`/tuning`、`/query-plan`、`/audit/architecture`、`/adr`、`/knowledge` | 治理端点 |

请求公共头：`X-Tenant-Id`、`X-User-Id`、`X-Data-Perm`（`self` 时 `owner_user_id` 必须等于 `X-User-Id`）、`X-Column-Perm`；POST 另需 `Content-Type: application/json`。

## 五、安全提示

- 本目录与 CORS `*` 仅用于**测试环境**；测试结束后关闭或移除暴露端口。
- 服务端开启认证（环境变量 `HYPERFLOW_API_TOKEN` 或 `.withTokenVerifier(...)`）时，在页面「连接设置」填入令牌，页面请求会自动携带 `Authorization: Bearer <token>`。
- 生产环境请按 `docs/` 下的部署与合规说明启用认证（`CrudHttpAdapter.withTokenVerifier`）并限制 Origin。
