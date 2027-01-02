#!/usr/bin/env python3
"""网络电商系统端到端冒烟断言（约 35 项），覆盖认证/角色/敏感字段/规则/购物车隔离/下单扣库存/支付/取消退库存/关系端点/统计。"""
import json
import sys
import urllib.error
import urllib.request

HOST = sys.argv[2] if len(sys.argv) > 2 else "127.0.0.1"
BASE = "http://" + HOST + ":" + (sys.argv[1] if len(sys.argv) > 1 else "18091")
COUNT = 0


def req(method, path, body=None, token=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=10) as resp:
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


def check(cond, label):
    global COUNT
    if not cond:
        raise AssertionError("FAIL: " + label)
    COUNT += 1
    print("  PASS:", label)


def act(name, body, token=None):
    return req("POST", "/actions/" + name, body, token)


def login(username, password):
    return req("POST", "/auth/login", {"username": username, "password": password})


def main():
    # 1. 认证与角色
    status, _ = act("product.list", {})
    check(status == 401, "未认证请求全站 401")
    check(login("admin", "wrong-pass")[0] == 401, "错误口令登录 401（fail-closed）")
    s, admin_login = login("admin", "admin-pass-2027")
    check(s == 200 and "admin" in admin_login.get("roles", []), "管理员 PBKDF2 登录成功")
    admin = admin_login["token"]
    s, alice_login = login("alice", "alice-pass-2027")
    check(s == 200, "买家 alice 登录成功")
    alice = alice_login["token"]
    s, bob_login = login("bob", "bob-pass-2027")
    check(s == 200, "买家 bob 登录成功")
    bob = bob_login["token"]
    check(req("GET", "/auth/users")[0] == 401, "用户目录无令牌 401")
    check(req("GET", "/auth/users", token=alice)[0] == 403, "买家读取用户目录 403")
    s, users = req("GET", "/auth/users", token=admin)
    check(s == 200 and len(users.get("users", [])) == 3, "管理员读取用户目录 3 人")
    check(all("token" not in u and "passwordHash" not in u for u in users["users"]),
          "用户摘要不回显令牌与口令哈希")

    # 2. 商品目录与声明式规则
    s, seeded = act("shop.seedDemo", {}, admin)
    check(s == 200 and seeded["seeded"] == 10, "示例种子写入 10 件商品")
    s, plist = act("product.list", {}, alice)
    check(s == 200 and plist["total"] == 10, "买家商品列表 10 件")
    check(all("costPriceCents" not in p for p in plist["products"]), "买家看不到敏感成本价")
    s, detail = act("product.detail", {"id": 1}, alice)
    check(s == 200 and "costPriceCents" not in detail, "商品详情同样隐藏成本价")
    s, admin_list = act("product.list", {}, admin)
    check(s == 200 and "costPriceCents" in admin_list["products"][0], "管理员可见成本价")
    s, _ = act("product.create", {"sku": "SKU-BAD", "name": "非法价格", "category": "DIGITAL",
                                  "price_cents": 0, "stock": 5}, admin)
    check(s == 400, "声明式规则拦截 price_cents=0")
    s, created = act("product.create", {"sku": "SKU-NEW-1", "name": "测试商品", "category": "DIGITAL",
                                        "price_cents": 1234, "stock": 20}, admin)
    check(s == 200 and created["sku"] == "SKU-NEW-1", "管理员创建商品成功")
    s, _ = act("product.create", {"sku": "SKU-NEW-1", "name": "重复 SKU", "category": "DIGITAL",
                                  "price_cents": 100, "stock": 1}, admin)
    check(s == 400, "重复 SKU 被拒绝")
    s, _ = act("product.create", {"sku": "SKU-FORBID", "name": "越权创建", "category": "BOOK",
                                  "price_cents": 100, "stock": 1}, alice)
    check(s == 400, "买家创建商品被拒绝")
    s, batch = act("product.import", {"products": [
        {"sku": "SKU-B-1", "name": "批量商品一", "category": "BOOK", "price_cents": 1000, "stock": 5},
        {"sku": "SKU-B-2", "name": "批量商品二", "category": "HOME", "price_cents": 2000, "stock": 6}
    ]}, admin)
    check(s == 200 and batch["imported"] == 2, "批量导入 2 件商品（原子写）")
    s, _ = act("product.import", {"products": [
        {"sku": "SKU-B-3", "name": "失败批次一", "category": "BOOK", "price_cents": 1000, "stock": 5},
        {"sku": "SKU-B-1", "name": "重复 SKU", "category": "BOOK", "price_cents": 1000, "stock": 5}
    ]}, admin)
    check(s == 400, "批次内重复 SKU 拒绝")
    s, after = act("product.list", {"keyword": "SKU-B-3"}, admin)
    check(s == 200 and after["total"] == 0, "失败批次整体回滚，无半截数据")
    s, pstats = act("product.stats", {}, admin)
    check(s == 200 and pstats["summary"]["productCount"] == 13 and pstats["summary"]["lowStockCount"] >= 1,
          "管理员库存统计准确且识别低库存")

    # 3. 购物车与租户/用户隔离
    s, p1 = act("product.detail", {"id": 1}, alice)
    price1 = p1["priceCents"]
    check(price1 == 59900, "示例商品价格单位为分")
    s, ci = act("cart.add", {"productId": 1, "quantity": 2}, alice)
    check(s == 200 and ci["quantity"] == 2, "alice 加入购物车 2 件")
    s, ci = act("cart.add", {"productId": 1, "quantity": 1}, alice)
    check(s == 200 and ci["quantity"] == 3, "同商品加购自动合并数量")
    s, bob_cart = act("cart.list", {}, bob)
    check(s == 200 and bob_cart["totalQuantity"] == 0, "bob 购物车隔离为空")
    s, _ = act("cart.update", {"id": ci["id"], "quantity": 2}, alice)
    s, cart = act("cart.list", {}, alice)
    check(s == 200 and cart["totalQuantity"] == 2 and cart["totalCents"] == 2 * price1,
          "购物车更新与金额汇总正确")
    s, _ = act("cart.add", {"productId": 1, "quantity": 99}, alice)
    check(s == 400, "加购数量超过库存被拒绝")
    s, _ = act("cart.update", {"id": ci["id"], "quantity": 0}, alice)
    check(s == 400, "数量 0 被声明式规则拒绝")

    # 4. 下单、CAS 扣库存、支付、取消退库存
    stock_before = p1["stock"]
    s, order = act("order.create", {"address": "上海市静安区演示路 1 号"}, alice)
    check(s == 200 and order["status"] == "CREATED" and order["totalCents"] == 2 * price1,
          "购物车结算生成 CREATED 订单且金额正确")
    oid = order["id"]
    s, p1_after = act("product.detail", {"id": 1}, alice)
    check(p1_after["stock"] == stock_before - 2, "CAS 扣减库存 2 件")
    s, cart = act("cart.list", {}, alice)
    check(cart["totalQuantity"] == 0, "订单与购物车清空原子提交")
    s, mine = act("order.myOrders", {}, alice)
    check(s == 200 and mine["total"] == 1, "alice 我的订单 1 条")
    s, bobs = act("order.myOrders", {}, bob)
    check(s == 200 and bobs["total"] == 0, "bob 订单列表隔离")
    s, _ = act("order.pay", {"id": oid}, bob)
    check(s == 400, "bob 无权支付 alice 的订单")
    s, paid = act("order.pay", {"id": oid}, alice)
    check(s == 200 and paid["status"] == "PAID", "alice 支付订单成功")
    s, _ = act("order.ship", {"id": oid}, alice)
    check(s == 400, "买家不可发货")
    s, cancelled = act("order.cancel", {"id": oid}, alice)
    check(s == 200 and cancelled["status"] == "CANCELLED", "已支付订单可取消")
    s, p1_restored = act("product.detail", {"id": 1}, alice)
    check(p1_restored["stock"] == stock_before, "取消订单库存已恢复")

    # 5. 履约闭环、关系端点与统计
    check(act("cart.add", {"productId": 1, "quantity": 1}, alice)[0] == 200, "取消订单后重新加购")
    s, o2 = act("order.create", {"address": "北京市海淀区演示路 2 号"}, alice)
    check(s == 200, "再次下单成功")
    oid2 = o2["id"]
    check(act("order.pay", {"id": oid2}, alice)[1]["status"] == "PAID", "订单二支付")
    check(act("order.ship", {"id": oid2}, admin)[1]["status"] == "SHIPPED", "管理员发货")
    check(act("order.complete", {"id": oid2}, admin)[1]["status"] == "COMPLETED", "管理员确认完成")
    s, rel = req("GET", "/api/t_order/%d/items" % oid2, token=admin)
    check(s == 200 and isinstance(rel, list) and len(rel) >= 1, "一对多关系端点返回订单明细")
    s, detail = act("order.detail", {"id": oid2}, alice)
    check(s == 200 and len(detail.get("items", [])) >= 1, "订单详情含商品明细")
    s, stats = act("order.stats", {}, admin)
    check(s == 200 and stats["summary"]["orderCount"] == 2
          and stats["summary"]["revenueCents"] == price1,
          "销售统计订单数与已履约营收正确（取消订单不计营收）")
    check(stats["summary"]["soldUnits"] >= 3 and len(stats["topProducts"]) >= 1,
          "热销商品榜统计正确")
    s, _ = act("order.stats", {}, alice)
    check(s == 400, "买家不可查看全站销售统计")
    s, _ = act("product.delete", {"id": 1}, admin)
    check(s == 400, "已有订单明细的商品不可删除（防破坏历史订单）")
    s, page = req("GET", "/shop/")
    check(s == 200 and "HyperFlow" in str(page), "静态商城页面可访问")
    s, audit = req("GET", "/auth/audit", token=admin)
    check(s == 200 and len(audit.get("events", [])) >= 3, "登录审计记录可查")
    check("admin-pass-2027" not in json.dumps(audit), "审计不含口令明文")

    print("ALL_CHECKS_PASSED (%d assertions)" % COUNT)


if __name__ == "__main__":
    main()
