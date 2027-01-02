# 网络电商系统（HyperFlow 框架示例）

基于 HyperFlow 框架从零构建的 B2C 网络电商示例，覆盖「商品目录 → 购物车 → 下单结算（优惠券抵扣 + 地址簿联动）→ 支付/取消/发货/完成 → 商品评价 → 退款售后 → 库存与销售统计」完整闭环。业务代码仅依赖 Domain / SPI（`models.json` + `EcommerceApp.java`），零框架注解、零第三方 compile 依赖；金额统一以**分（LONG）**表示，规避浮点与 JSON 精度问题。

## 文件

| 文件 | 说明 |
|---|---|
| `models.json` | 8 个模型声明：`Product`（唯一 SKU、敏感成本价、枚举分类/状态、价格/库存范围、一对多 `reviews`）、`CartItem`、`Order`（唯一订单号、一对多 `items`/`refunds`、优惠券字段）、`OrderItem`、`Review`（评分 1~5、一对多宿主）、`Coupon`（唯一券码、满减门槛）、`Address`（敏感联系电话）、`Refund`（退款状态机） |
| `users.json` | 演示动态身份目录：6 个用户（双租户 t1/t2 + 运营角色），PBKDF2WithHmacSHA256 口令哈希、角色与权限分层（`data:all,columns:all` / `data:all`（运营，无敏感列）/ `data:self`） |
| `EcommerceApp.java` | 纯业务服务 `ShopService`（35 个动作）+ 启动器装配；存储统一包装 `InstrumentedRecordStore`（业务与管理端共享同一监控指标） |
| `index.html` | 单文件 Web UI：登录、商品浏览/筛选、购物车、我的订单、优惠券、收货地址、退款售后、管理后台 |
| `smoke-test.sh` | 一键端到端验收：依次在干净实例上运行 5 组测试（smoke/framework/concurrency/production/restart） |
| `smoke_check.py` | 业务闭环冒烟（115 项断言，含评价/优惠券/地址/退款/多租户/运营角色/超时关单/物流单号/订单分页） |
| `framework_check.py` | 框架能力全景验收（59 项断言，9 大能力组，支持 `--json` 结构化报告） |
| `concurrency_check.py` | 高并发库存一致性压测（多买家并发抢购，验证 CAS 无超卖） |
| `production_check.py` | 生产运维验收：登录失败限流 429 与审计、用户管控增删改密生命周期、并发重复支付幂等、重启持久化（`--suite restart_setup/restart_verify`） |

## 运行

```bash
# 1) 构建可运行单 jar
mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh

# 2) 编译业务类（Java 21+）
javac --release 21 -cp dist/hyperflow-demo.jar -d examples/ecommerce/classes examples/ecommerce/EcommerceApp.java

# 3) 启动（Windows classpath 用分号，Linux/macOS 用冒号）
java -cp "dist/hyperflow-demo.jar;examples/ecommerce/classes" EcommerceApp 8080 \
  examples/ecommerce/models.json examples/ecommerce data/ecommerce examples/ecommerce/users.json

# 4) 打开商城页面
# http://127.0.0.1:8080/shop/
```

演示身份（`POST /auth/login` 换取令牌，口令仅用于本地演示）：

| 用户 | 口令 | 角色 | 权限 |
|---|---|---|---|
| `admin` | `admin-pass-2027` | admin | t1 · `data:all`、`columns:all`（可见成本价、管理商品/发货/统计） |
| `alice` | `alice-pass-2027` | buyer | t1 · `data:self`（仅自己的购物车/订单，不可见成本价） |
| `bob` | `bob-pass-2027` | buyer | t1 · `data:self` |
| `ops` | `ops-pass-2027` | operator | t1 · `data:all`（可管理商品，无 `columns:all` 看不到成本价；非 admin 角色不可读用户目录） |
| `t2admin` | `t2admin-pass-2027` | admin | t2 · `data:all`、`columns:all`（独立租户管理员） |
| `t2buyer` | `t2buyer-pass-2027` | buyer | t2 · `data:self`（t2 租户买家，跨租户数据隔离） |

生产部署可通过 `HYPERFLOW_USERS_FILE`、`HYPERFLOW_TLS_KEYSTORE`、`HYPERFLOW_GLOBAL_RATE_LIMIT` 环境变量启用多用户目录、HTTPS 与全局限流，无需改动任何业务代码。

## 业务动作一览（`POST /actions/{name}`，需 Bearer 令牌）

| 分组 | 动作 |
|---|---|
| 初始化 | `shop.seedDemo`（管理员，写入 10 件示例商品） |
| 商品目录 | `product.list`（分类/关键词/排序，买家仅见在售且隐藏成本价）、`product.detail`、`product.create/update/delete/import`（管理员）、`product.stats`（管理员库存与低库存预警） |
| 购物车 | `cart.add`（同商品自动合并数量）、`cart.update`、`cart.remove`、`cart.list`、`cart.clear` |
| 订单 | `order.create`（购物车结算，支持 `addressId`/`couponCode`）、`order.pay`、`order.cancel`（退库存）、`order.ship`（可传 `trackingNo` 物流单号）/`order.complete`（管理员履约）、`order.detail`、`order.myOrders`（支持 `status` 过滤与 `pageNo/pageSize` 分页）、`order.stats`（管理员销售统计）、`order.closeExpired`（管理员关闭超时未支付订单并释放库存，`maxAgeSeconds` 默认 1800） |
| 商品评价 | `review.create`（已完成订单限购商品、每单每商品限评一次）、`review.list`（按 `product_id` 二级索引下推）、`review.stats`（评分统计与分布） |
| 优惠券 | `coupon.create`（管理员发放、唯一券码）、`coupon.list`、`coupon.redeem`（满减门槛校验与单次核销） |
| 收货地址 | `address.add`（首个自动默认）、`address.list`（敏感电话按列级权限隐藏）、`address.setDefault`、`address.remove` |
| 退款售后 | `refund.apply`（PAID/SHIPPED/COMPLETED 可申请、幂等防重）、`refund.list`、`refund.decide`（管理员批准恢复库存并取消订单 / 驳回） |

## 演示的框架能力

1. **声明式元数据闭环**：`models.json` 一份声明驱动 CRUD/REST/OpenAPI、字段规则、唯一约束、一对多关系端点（`GET /api/t_order/{id}/items`）、敏感字段隐藏与行级权限。
2. **动态身份与运营面**：`FileUserDirectory` + PBKDF2 口令登录 `/auth/login`、失败窗口限流 429、登录审计 `/auth/audit`（不含口令）、admin-only 用户管控 `/auth/users`；改用户文件无需重启（mtime 热更新）。
3. **业务网关**：`BusinessGateway.validate` 复用 models.json 声明式规则；`cart.list` / `order.myOrders` 走 `BusinessGateway.query` 过滤排序下推，权限过滤先行。
4. **持久化序列器**：`SequencerPort` 发放商品/购物车/订单/明细主键，重启不回退、绑定时从存量数据恢复水位。
5. **CAS 乐观锁库存**：`order.create` 逐商品 CAS 扣减库存（冲突重试），`order.cancel` 恢复库存。
6. **批量原子结算与补偿**：`RecordStorePort.batch` 一次提交「订单 + 明细 + 清空购物车」；若批量失败，按当前版本 CAS 补偿已扣减库存（Saga 式补偿）。
7. **安全与治理**：令牌认证、敏感成本价按列级权限隐藏、越权操作 400、结构化错误体 `{"error","detail"}`、稳定性管道免费获得。

## 治理语义边界

- 商品目录属于租户共享资源（买家要浏览管理员创建的商品），`product.list/detail` 经租户级读取并自行按角色裁剪敏感字段；购物车与订单属于用户域数据，经 `BusinessGateway` + 业务属主校验双重保障。
- 批量导入商品使用 `store.batch`（原子写，失败整体回滚，不留半截商品）；不支持批写的存储自动降级为逐条写入。
- 类型化列存储（`TypedJdbcCatalogStore`）在 `-Pprod-adapters` 下可替换 `FileRecordStore`，但生产需按 `ExecutionPlan` 注册模型；本示例默认走纯 JDK 文件存储，零外部依赖即可运行。

## 自动化验证

```bash
mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh
bash examples/ecommerce/smoke-test.sh
# 一键依次运行 5 组验收，输出 ECOMMERCE_ALL_SUITES_OK
```

五组验收（每组独立数据目录 + 独立用户文件副本，互不污染）：

1. **业务闭环 `smoke_check.py`（115 项断言）**：未认证 401、PBKDF2 登录与错误口令、用户目录角色鉴权（401/403）、种子商品、敏感成本价隐藏、声明式规则校验、重复 SKU、批量导入原子回滚、库存统计、购物车合并与用户隔离、下单 CAS 扣库存与原子清车、支付/取消退库存、履约状态机、地址簿与敏感电话脱敏、优惠券满减与单次核销、评价规则与评分统计、退款状态机与库存恢复、**多租户隔离（t1/t2）与运营角色（无敏感列）**、**发货物流单号、超时自动关单释放库存、订单状态筛选与分页**、一对多关系端点、销售统计、静态页面与登录审计。
2. **框架能力全景 `framework_check.py`（59 项断言，9 组）**：① 认证与动态身份 ② 授权与身份来源铁律（H1 防伪造头）③ 声明式元数据/字段规则/敏感脱敏/结构化错误 ④ 唯一约束与批量原子写 ⑤ 查询下推/排序/二级索引/一对多 ⑥ CAS 乐观锁/持久化序列器/行级隔离 ⑦ 可观测性（`/metrics` 黄金四指标 + 存储监控段、`/health`、`/openapi.json` 扩展元数据）⑧ 静态站点/路径穿越防护/稳定性管道头透传 ⑨ **幂等重放（X-Request-Id 重复下单/重复支付不重复扣库存）**。支持 `--json` 输出结构化能力矩阵。
3. **高并发一致性 `concurrency_check.py`**：通过 `POST /auth/users` 动态创建 24 个独立买家抢购 8 件限量库存（可参数化 `--buyers/--stock`），验证成功下单数 = 库存、最终库存 = 0、无超卖、订单 ID 唯一、0 非预期状态码；同时验证用户目录热新增与登录审计。
4. **生产运维 `production_check.py`（24 项断言）**：登录失败窗口限流（5 次 401 → 429 + `retryAfterMs` + 审计 RATE_LIMITED，按用户名隔离）、用户管控生命周期（创建/登录/改密令牌不变/删除后令牌立即失效、非 admin 403）、`/metrics` 存储监控段、并发重复支付仅 1 次成功。
5. **重启持久化（`restart_setup` → 停止 → 同目录重启 → `restart_verify`，9 项断言）**：商品/订单/库存/动态用户跨重启持久化，序列器不回退（新商品/新订单 ID 严格递增），重启后可继续下单扣库存。

> **并发 CAS 关键**：`deductStock` 严格遵循「先读版本、再读记录、最后 CAS」——若先读库存再取最新版本号，并发时后提交者会用新版本号基于过期库存写入导致超卖。115/59 项与 24 并发抢购实测均覆盖此回归。

## 服务器实机验证

已在局域网 Linux 服务器（仅 JRE 21，无 javac/外部中间件）完成独立部署：上传单 jar、本地 `javac --release 21` 编译的业务类、模型/用户/页面三个配置文件即启动；服务器端执行 53 项冒烟断言全通过，数据与订单闭环正常。运维放行服务端口后，从本机经局域网直连（`/health/ready`、`/shop/` 与全部 53 项断言）亦全部通过——`smoke_check.py` 支持可选主机参数：`python examples/ecommerce/smoke_check.py <port> <host>`（默认 `127.0.0.1`）。生产访问仍建议前置反向代理做 TLS 终止与 WAF。
