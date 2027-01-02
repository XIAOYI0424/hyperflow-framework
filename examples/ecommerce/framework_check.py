#!/usr/bin/env python3
"""HyperFlow 框架能力全景验收测试（以网络电商系统为真实业务载体）。

与 smoke_check.py（业务闭环）分工：本脚本逐项验证框架底座能力——
认证/身份/授权/脱敏/声明式元数据/唯一约束/关系/二级索引/查询下推/
CAS/批量原子写/序列器/可观测/治理端点/错误结构/静态站点/安全边界，
按能力分组输出结构化结果，任一断言失败即以非零码退出。

用法：python framework_check.py [port] [host] [--json]
"""
import json
import sys
import urllib.error
import urllib.request

HOST = "127.0.0.1"
PORT = "18091"
AS_JSON = "--json" in sys.argv
args = [a for a in sys.argv[1:] if a != "--json"]
if args:
    PORT = args[0]
if len(args) > 1:
    HOST = args[1]
BASE = "http://" + HOST + ":" + PORT

GROUPS = []          # [(group, [(label, ok), ...])]
CURRENT = None
COUNT = 0
FAILED = 0


def group(name):
    global CURRENT
    CURRENT = (name, [])
    GROUPS.append(CURRENT)


def check(cond, label):
    global COUNT, FAILED
    COUNT += 1
    ok = bool(cond)
    if not ok:
        FAILED += 1
    CURRENT[1].append((label, ok))
    if not ok:
        print("  FAIL:", label)
    return ok


def req(method, path, body=None, token=None, headers=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if headers:
        h.update(headers)
    request = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(request, timeout=15) as resp:
            text = resp.read().decode("utf-8")
            try:
                return resp.status, (json.loads(text) if text else None)
            except ValueError:
                return resp.status, text
    except urllib.error.HTTPError as e:
        text = e.read().decode("utf-8")
        try:
            return e.code, json.loads(text)
        except Exception:
            return e.code, text


def act(name, body, token=None, headers=None):
    return req("POST", "/actions/" + name, body, token, headers)


def login(username, password):
    return req("POST", "/auth/login", {"username": username, "password": password})


def main():
    # 1. 认证与动态身份（PBKDF2 / fail-closed / 登录审计 / 用户目录）
    group("1. 认证与动态身份（FileUserDirectory + PBKDF2）")
    check(act("product.list", {})[0] == 401, "未认证全站 401 fail-closed")
    check(login("admin", "wrong")[0] == 401, "错误口令登录 401")
    check(login("ghost", "whatever")[0] == 401, "未知用户登录 401")
    s, adm = login("admin", "admin-pass-2027")
    check(s == 200 and "admin" in adm.get("roles", []), "管理员 PBKDF2 登录成功并携带角色")
    admin = adm["token"]
    s, ali = login("alice", "alice-pass-2027")
    check(s == 200 and "buyer" in ali.get("roles", []), "买家 PBKDF2 登录成功")
    alice = ali["token"]
    s, bob = login("bob", "bob-pass-2027")
    check(s == 200, "买家 bob 登录成功")
    bob = bob["token"]
    check(req("GET", "/auth/users")[0] == 401, "用户目录无令牌 401")
    check(req("GET", "/auth/users", token=alice)[0] == 403, "买家读用户目录 403")
    s, users = req("GET", "/auth/users", token=admin)
    check(s == 200 and len(users.get("users", [])) == 6, "管理员读取用户目录 6 人")
    check(all("passwordHash" not in u and "token" not in u for u in users["users"]),
          "用户摘要不回显口令哈希与令牌")
    s, audit = req("GET", "/auth/audit", token=admin)
    check(s == 200 and len(audit.get("events", [])) >= 3, "登录审计记录成功与失败事件")
    check("admin-pass-2027" not in json.dumps(audit), "审计不含口令明文")

    # 2. 授权与身份绑定（H1 修复：伪造身份头无效）
    group("2. 授权与身份来源铁律（H1 防身份伪造）")
    s, _ = act("shop.seedDemo", {}, admin)
    check(s == 200, "管理员执行种子初始化")
    # 管理员伪造买家头仍应维持 admin 身份（可创建商品）
    s, forged = act("product.create", {"sku": "SKU-FORGED-ADMIN", "name": "伪造头仍为管理员",
                                       "category": "DIGITAL", "price_cents": 500, "stock": 5},
                    admin, {"X-User-Id": "bob", "X-Data-Perm": "self", "X-Roles": "buyer"})
    check(s == 200, "管理员携带伪造降级头仍按令牌身份判定（不被降级）")
    # 买家伪造管理员头仍不可创建商品
    s, _ = act("product.create", {"sku": "SKU-FORGED-BUYER", "name": "伪造提权",
                                  "category": "DIGITAL", "price_cents": 500, "stock": 5},
               alice, {"X-User-Id": "admin", "X-Data-Perm": "all", "X-Roles": "admin"})
    check(s == 400, "买家伪造提权头无效（身份唯一来源为令牌）")
    s, _ = act("product.stats", {}, alice, {"X-User-Id": "admin", "X-Roles": "admin"})
    check(s == 400, "买家伪造管理员头不可访问管理统计")

    # 3. 声明式元数据与敏感字段脱敏
    group("3. 声明式元数据 / 字段规则 / 敏感脱敏")
    s, plist = act("product.list", {}, alice)
    check(s == 200 and plist["total"] == 11, "买家商品目录列表（10 种子 + 1 伪造头测试商品）")
    check(all("costPriceCents" not in p for p in plist["products"]), "买家不可见敏感成本价（列级脱敏）")
    s, admin_list = act("product.list", {}, admin)
    check(s == 200 and all("costPriceCents" in p for p in admin_list["products"]),
          "管理员可见成本价（columns:all）")
    s, _ = act("product.create", {"sku": "SKU-BAD-PRICE", "name": "非法价格",
                                  "category": "DIGITAL", "price_cents": 0, "stock": 5}, admin)
    check(s == 400, "声明式规则 min 拦截 price_cents=0")
    s, _ = act("product.create", {"sku": "SKU-BAD-ENUM", "name": "非法分类",
                                  "category": "UNKNOWN", "price_cents": 100, "stock": 5}, admin)
    check(s == 400, "声明式规则 enum 拦截非法分类")
    s, _ = act("product.create", {"sku": "A", "name": "非法SKU",
                                  "category": "BOOK", "price_cents": 100, "stock": 5}, admin)
    check(s == 400, "声明式规则 minLength 拦截过短 SKU")
    s, err = act("product.create", {"sku": "SKU-ERR-SHAPE", "name": "错误体测试",
                                    "category": "BOOK", "price_cents": 100, "stock": 5}, admin)
    check(s == 200, "合法商品创建成功")
    s, err = act("product.create", {"sku": "SKU-ERR-SHAPE", "name": "重复",
                                    "category": "BOOK", "price_cents": 100, "stock": 5}, admin)
    check(s == 400 and isinstance(err, dict) and "error" in err,
          "结构化错误体 {\"error\",...}（唯一约束违规）")

    # 4. 唯一约束 / 批量原子写 / 声明式规则复用
    group("4. 唯一约束与批量原子写（batch 事务语义）")
    s, batch = act("product.import", {"products": [
        {"sku": "SKU-ATOM-1", "name": "原子商品一", "category": "BOOK", "price_cents": 900, "stock": 9},
        {"sku": "SKU-ATOM-2", "name": "原子商品二", "category": "HOME", "price_cents": 800, "stock": 8}
    ]}, admin)
    check(s == 200 and batch["imported"] == 2, "批量导入 2 件商品原子提交")
    s, _ = act("product.import", {"products": [
        {"sku": "SKU-ATOM-3", "name": "正常商品", "category": "BOOK", "price_cents": 900, "stock": 9},
        {"sku": "SKU-ATOM-1", "name": "重复导致回滚", "category": "BOOK", "price_cents": 900, "stock": 9}
    ]}, admin)
    check(s == 400, "批次内唯一约束冲突拒绝整个批次")
    s, after = act("product.list", {"keyword": "SKU-ATOM-3"}, admin)
    check(s == 200 and after["total"] == 0, "失败批次整体回滚，无半截写入")

    # 5. 条件查询下推 / 排序 / 分页 / 二级索引
    group("5. 查询下推（BusinessGateway + 二级索引 + 排序分页）")
    s, filtered = act("product.list", {"category": "DIGITAL", "sort": "price_asc"}, alice)
    prices = [p["priceCents"] for p in filtered["products"]]
    check(s == 200 and prices == sorted(prices), "分类过滤 + 价格升序排序正确")
    s, filtered2 = act("product.list", {"category": "DIGITAL", "sort": "price_desc"}, alice)
    prices2 = [p["priceCents"] for p in filtered2["products"]]
    check(s == 200 and prices2 == sorted(prices2, reverse=True), "价格降序排序正确")
    s, kw = act("product.list", {"keyword": "耳机"}, alice)
    check(s == 200 and kw["total"] >= 1, "关键词模糊检索正确")
    # 购物车/订单查询走 BusinessGateway.query（过滤先行 + 排序下推）
    s, _ = act("cart.add", {"productId": 1, "quantity": 1}, alice)
    s, cart = act("cart.list", {}, alice)
    check(s == 200 and cart["totalQuantity"] == 1, "购物车受治理查询与金额汇总")
    s, order = act("order.create", {"address": "上海市测试路 10 号"}, alice)
    check(s == 200 and order["status"] == "CREATED", "下单结算成功")
    oid = order["id"]
    s, api_page = req("GET", "/api/t_order?pageNo=1&pageSize=1", token=None,
                      headers={"X-Tenant-Id": "t1", "X-User-Id": "alice",
                               "X-Data-Perm": "all", "X-Column-Perm": "all"})
    # 认证启用时客户端身份头被忽略 -> 401（无令牌）
    check(s == 401, "REST 端点在认证启用时同样要求令牌")
    s, rel = req("GET", "/api/t_order/%d/items" % oid, token=admin)
    check(s == 200 and isinstance(rel, list) and len(rel) >= 1, "一对多关系端点（权限复核后返回）")

    # 6. CAS 乐观锁 / 持久化序列器 / 行级权限隔离
    group("6. CAS 乐观锁 / 序列器 / 行级数据权限")
    s, p_before = act("product.detail", {"id": 1}, alice)
    stock_before = p_before["stock"]
    check(stock_before >= 1, "商品库存可读")
    s, bob_orders = act("order.myOrders", {}, bob)
    check(s == 200 and bob_orders["total"] == 0, "bob 无法看到 alice 的订单（行级隔离）")
    s, _ = act("order.pay", {"id": oid}, bob)
    check(s == 400, "bob 无权支付 alice 的订单（属主校验）")
    s, paid = act("order.pay", {"id": oid}, alice)
    check(s == 200 and paid["status"] == "PAID", "CAS 状态流转：CREATED→PAID")
    s, _ = act("order.pay", {"id": oid}, alice)
    check(s == 400, "重复支付被状态机拒绝")
    s, cancelled = act("order.cancel", {"id": oid}, alice)
    check(s == 200 and cancelled["status"] == "CANCELLED", "取消订单 CAS 流转")
    s, p_after = act("product.detail", {"id": 1}, alice)
    check(p_after["stock"] == stock_before + 1, "取消订单 CAS 恢复本次下单扣减的 1 件库存")
    s, stats = act("order.stats", {}, admin)
    check(s == 200 and "orderCount" in stats["summary"], "持久化序列器生成的订单可被统计")

    # 7. 可观测性：/metrics 黄金四指标 + 存储监控段 + 健康探针 + OpenAPI
    group("7. 可观测性（/metrics + 存储监控 + /health + /openapi.json）")
    s, live = req("GET", "/health/live")
    check(s == 200 and live.get("status") == "UP", "/health/live 存活探针 UP")
    s, ready = req("GET", "/health/ready")
    check(s == 200 and ready.get("status") == "READY", "/health/ready 就绪探针 READY")
    s, metrics = req("GET", "/metrics")
    check(s == 200 and "hyperflow_traffic" in str(metrics), "/metrics 黄金四指标（traffic）")
    check("hyperflow_errors" in str(metrics) and "hyperflow_p99_ms" in str(metrics),
          "/metrics 含 errors / p99 指标")
    check("hyperflow_store_total{" in str(metrics) and "hyperflow_store_failures{" in str(metrics),
          "/metrics 含存储监控「模型×操作」指标段")
    s, openapi = req("GET", "/openapi.json")
    check(s == 200 and "components" in openapi and len(openapi["components"]["schemas"]) == 8,
          "/openapi.json 自动生成 8 个模型 schema")
    order_schema = openapi["components"]["schemas"]["Order"]
    check("items" in [r["name"] for r in order_schema.get("x-relations", [])]
          and "refunds" in [r["name"] for r in order_schema.get("x-relations", [])],
          "OpenAPI x-relations 元数据完整（items/refunds）")
    product_schema = openapi["components"]["schemas"]["Product"]
    check("sku" in product_schema.get("x-unique", []), "OpenAPI x-unique 元数据暴露唯一约束")

    # 8. 静态站点 / 路径穿越防护 / 稳定吞吐
    group("8. 静态站点 / 安全边界 / 稳定性管道")
    s, page = req("GET", "/shop/")
    check(s == 200 and "HyperFlow" in str(page), "静态商城页面托管可用")
    s, _ = req("GET", "/shop/../users.json", token=admin)
    check(s in (400, 403, 404), "静态站点路径穿越被拦截")
    # 幂等头与追踪头不破坏请求（稳定性管道透传）
    s, _ = act("product.list", {}, alice, {"X-Request-Id": "fw-check-idem-1", "X-Trace-Id": "fw-check-trace-1"})
    check(s == 200, "X-Request-Id / X-Trace-Id 稳定性管道头透传正常")
    # 连续请求的稳定性（无 5xx）
    codes = [act("product.detail", {"id": 2}, alice)[0] for _ in range(20)]
    check(all(c == 200 for c in codes), "连续 20 次受治理请求全部 200（无抖动/5xx）")

    # 9. 幂等重放（X-Request-Id 防重复提交，生产高频场景）
    group("9. 幂等重放（IdempotencyStage 按 X-Request-Id 防重）")
    s, p2_before = act("product.detail", {"id": 2}, alice)
    stock2 = p2_before["stock"]
    check(act("cart.add", {"productId": 2, "quantity": 1}, alice)[0] == 200, "幂等测试加购商品 2")
    idem_create = {"X-Request-Id": "fw-idem-create-1001"}
    s1, first = act("order.create", {"address": "幂等下单地址"}, alice, idem_create)
    s2, second = act("order.create", {"address": "幂等下单地址"}, alice, idem_create)
    check(s1 == 200 and s2 == 200 and first["id"] == second["id"],
          "相同 X-Request-Id 重复下单返回同一订单（不重复建单）")
    s, p2_after = act("product.detail", {"id": 2}, alice)
    check(p2_after["stock"] == stock2 - 1, "幂等重放不重复扣减库存（仅扣 1 件）")
    idem_order = first["id"]
    pay_headers = {"X-Request-Id": "fw-idem-pay-2001"}
    s1, pay1 = act("order.pay", {"id": idem_order}, alice, pay_headers)
    s2, pay2 = act("order.pay", {"id": idem_order}, alice, pay_headers)
    check(s1 == 200 and s2 == 200 and pay1.get("status") == "PAID" and pay2.get("status") == "PAID",
          "相同 X-Request-Id 重复支付幂等返回成功（首次已置 PAID）")
    s3, _ = act("order.pay", {"id": idem_order}, alice, {"X-Request-Id": "fw-idem-pay-2002"})
    check(s3 == 400, "不同 X-Request-Id 再次支付被状态机拒绝（非幂等请求不重放）")

    # 汇总输出
    print("\n=== HyperFlow 框架能力全景验收 ===")
    for name, items in GROUPS:
        passed = sum(1 for _, ok in items if ok)
        print("  [%d/%d] %s" % (passed, len(items), name))
    print("TOTAL: %d/%d passed, %d failed" % (COUNT - FAILED, COUNT, FAILED))
    if AS_JSON:
        report = {"total": COUNT, "passed": COUNT - FAILED, "failed": FAILED,
                  "groups": [{"name": n, "checks": [{"label": l, "passed": ok} for l, ok in items]}
                             for n, items in GROUPS]}
        print("FRAMEWORK_AUDIT_JSON=" + json.dumps(report, ensure_ascii=False))
    if FAILED:
        raise SystemExit(1)
    print("FRAMEWORK_CHECK_ALL_PASSED")


if __name__ == "__main__":
    main()
