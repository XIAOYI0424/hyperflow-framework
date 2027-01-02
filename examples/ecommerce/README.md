# 网络电商系统（HyperFlow 框架示例）

基于 HyperFlow 框架从零构建的 B2C 网络电商示例，覆盖「商品目录 → 购物车 → 下单结算 → 支付/取消/发货/完成 → 库存与销售统计」完整闭环。业务代码仅依赖 Domain / SPI（`models.json` + `EcommerceApp.java`），零框架注解、零第三方 compile 依赖；金额统一以**分（LONG）**表示，规避浮点与 JSON 精度问题。

## 文件

| 文件 | 说明 |
|---|---|
| `models.json` | 4 个模型声明：`Product`（唯一 SKU、敏感成本价、枚举分类/状态、价格/库存范围）、`CartItem`（用户域行级权限）、`Order`（唯一订单号、一对多关系 `items`）、`OrderItem`（订单明细，关联 `order_id` 索引） |
| `users.json` | 演示动态身份目录：admin / alice / bob 三个用户，PBKDF2WithHmacSHA256 口令哈希、角色与权限（`data:all,columns:all` vs `data:self`） |
| `EcommerceApp.java` | 纯业务服务 `ShopService`（23 个动作）+ 启动器装配 |
| `index.html` | 单文件 Web UI：登录、商品浏览/筛选、购物车、我的订单、管理后台（商品管理/库存/销售统计） |
| `smoke-test.sh` / `smoke_check.py` | 端到端冒烟（53 项断言） |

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
| `admin` | `admin-pass-2027` | admin | `data:all`、`columns:all`（可见成本价、管理商品/发货/统计） |
| `alice` | `alice-pass-2027` | buyer | `data:self`（仅自己的购物车/订单，不可见成本价） |
| `bob` | `bob-pass-2027` | buyer | `data:self` |

生产部署可通过 `HYPERFLOW_USERS_FILE`、`HYPERFLOW_TLS_KEYSTORE`、`HYPERFLOW_GLOBAL_RATE_LIMIT` 环境变量启用多用户目录、HTTPS 与全局限流，无需改动任何业务代码。

## 业务动作一览（`POST /actions/{name}`，需 Bearer 令牌）

| 分组 | 动作 |
|---|---|
| 初始化 | `shop.seedDemo`（管理员，写入 10 件示例商品） |
| 商品目录 | `product.list`（分类/关键词/排序，买家仅见在售且隐藏成本价）、`product.detail`、`product.create/update/delete/import`（管理员）、`product.stats`（管理员库存与低库存预警） |
| 购物车 | `cart.add`（同商品自动合并数量）、`cart.update`、`cart.remove`、`cart.list`、`cart.clear` |
| 订单 | `order.create`（购物车结算）、`order.pay`、`order.cancel`（退库存）、`order.ship`/`order.complete`（管理员履约）、`order.detail`、`order.myOrders`、`order.stats`（管理员销售统计） |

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
bash examples/ecommerce/smoke-test.sh
# 输出 ALL_CHECKS_PASSED (53 assertions) 与 ECOMMERCE_SMOKE_OK
```

53 项断言覆盖：未认证 401、PBKDF2 登录与错误口令、用户目录角色鉴权（401/403）、种子商品、敏感成本价隐藏、声明式规则校验、重复 SKU、批量导入原子回滚、库存统计、购物车合并与用户隔离、下单 CAS 扣库存与原子清车、支付/取消退库存、履约状态机、一对多关系端点、销售统计、静态页面与登录审计。

## 服务器实机验证

已在局域网 Linux 服务器（仅 JRE 21，无 javac/外部中间件）完成独立部署：上传单 jar、本地 `javac --release 21` 编译的业务类、模型/用户/页面三个配置文件即启动；服务器端执行 53 项冒烟断言全通过，数据与订单闭环正常。运维放行服务端口后，从本机经局域网直连（`/health/ready`、`/shop/` 与全部 53 项断言）亦全部通过——`smoke_check.py` 支持可选主机参数：`python examples/ecommerce/smoke_check.py <port> <host>`（默认 `127.0.0.1`）。生产访问仍建议前置反向代理做 TLS 终止与 WAF。
