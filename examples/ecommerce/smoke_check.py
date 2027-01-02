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
    check(s == 200 and len(users.get("users", [])) == 6, "管理员读取用户目录 6 人（双租户+运营角色）")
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

    # 6. 收货地址簿（用户域隔离 + 敏感电话脱敏 + 默认地址）
    s, addr = act("address.add", {"receiver": "张三", "phone": "13800138000",
                                  "detail": "上海市静安区南京西路 100 号"}, alice)
    check(s == 200 and addr["isDefault"], "首个收货地址自动成为默认且 phone 对买家隐藏"
          if "phone" not in addr else "首个收货地址自动成为默认")
    check("phone" not in addr, "买家地址视图隐藏敏感电话")
    s, addr2 = act("address.add", {"receiver": "李四", "phone": "13900139000",
                                   "detail": "北京市朝阳区建国路 200 号"}, alice)
    check(s == 200 and not addr2["isDefault"], "非首个地址默认不置顶")
    s, addr_list = act("address.list", {}, alice)
    check(s == 200 and addr_list["total"] == 2, "alice 地址簿 2 条")
    s, bob_addr = act("address.list", {}, bob)
    check(s == 200 and bob_addr["total"] == 0, "bob 地址簿与 alice 隔离")
    s, adm_addr = act("address.list", {}, admin)
    check(s == 200 and any("phone" in a for a in adm_addr["addresses"]), "管理员可见地址敏感电话")
    s, _ = act("address.setDefault", {"id": addr2["id"]}, alice)
    s, addr_list = act("address.list", {}, alice)
    check(s == 200 and any(a["isDefault"] and a["id"] == addr2["id"] for a in addr_list["addresses"]),
          "设置默认地址生效且旧默认被清除")
    s, _ = act("address.add", {"receiver": "X", "phone": "123", "detail": "短"}, alice)
    check(s == 400, "地址声明式规则拦截非法字段")

    # 7. 优惠券（唯一券码 + 满减门槛 + 下单抵扣 + 单次核销）
    s, _ = act("coupon.create", {"code": "SAVE1000", "discount_cents": 1000, "min_spend_cents": 10000}, admin)
    check(s == 200, "管理员发放优惠券")
    s, _ = act("coupon.create", {"code": "SAVE1000", "discount_cents": 500, "min_spend_cents": 0}, admin)
    check(s == 400, "重复券码被唯一约束拒绝")
    s, _ = act("coupon.create", {"code": "BAD", "discount_cents": 0, "min_spend_cents": 0}, admin)
    check(s == 400, "优惠券声明式规则拦截 discount=0")
    s, _ = act("coupon.create", {"code": "SAVE1000", "discount_cents": 1000, "min_spend_cents": 0}, alice)
    check(s == 400, "买家不可发放优惠券")
    s, clist = act("coupon.list", {}, alice)
    check(s == 200 and any(c["code"] == "SAVE1000" and c["status"] == "ACTIVE" for c in clist["coupons"]),
          "买家可查看在售优惠券")
    check(act("cart.add", {"productId": 1, "quantity": 1}, alice)[0] == 200, "为优惠券下单加购")
    s, o3 = act("order.create", {"addressId": addr2["id"], "couponCode": "SAVE1000"}, alice)
    check(s == 200 and o3.get("discountCents") == 1000 and o3["totalCents"] == price1 - 1000,
          "地址ID + 优惠券下单：满减抵扣与地址簿联动正确")
    s, clist = act("coupon.list", {}, admin)
    check(s == 200 and any(c["code"] == "SAVE1000" and c["status"] == "DISABLED" for c in clist["coupons"]),
          "优惠券单次使用后自动停用")
    check(act("order.pay", {"id": o3["id"]}, alice)[0] == 200, "优惠券订单支付成功")

    # 8. 商品评价（已购完成订单 + 评分规则 + 一对多关系 + 评分统计）
    s, _ = act("review.create", {"productId": 1, "orderId": o3["id"], "rating": 5, "comment": "很好用"}, alice)
    check(s == 400, "未完成订单不可评价")
    s, _ = act("review.create", {"productId": 1, "orderId": oid2, "rating": 6, "comment": "超赞"}, alice)
    check(s == 400, "评分声明式规则拦截 rating=6")
    s, _ = act("review.create", {"productId": 2, "orderId": oid2, "rating": 5, "comment": "未购买商品"}, alice)
    check(s == 400, "只能评价订单中实际购买的商品")
    s, rev = act("review.create", {"productId": 1, "orderId": oid2, "rating": 5, "comment": "音质出色，续航给力"}, alice)
    check(s == 200 and rev["rating"] == 5, "已完成订单商品评价成功")
    s, _ = act("review.create", {"productId": 1, "orderId": oid2, "rating": 4, "comment": "重复评价"}, alice)
    check(s == 400, "同一订单商品不可重复评价")
    s, rlist = act("review.list", {"productId": 1}, alice)
    check(s == 200 and rlist["total"] >= 1, "商品评价列表按 product_id 过滤（二级索引下推）")
    s, rstats = act("review.stats", {"productId": 1}, alice)
    check(s == 200 and rstats["reviewCount"] >= 1 and 1 <= rstats["avgRating"] <= 5,
          "商品评分统计与平均分正确")
    s, rel_reviews = req("GET", "/api/t_product/1/reviews", token=admin)
    check(s == 200 and isinstance(rel_reviews, list) and len(rel_reviews) >= 1,
          "商品→评价一对多关系端点可用")

    # 9. 退款 / 售后（状态机 + 幂等防重 + 管理员审批恢复库存）
    s, rf = act("refund.apply", {"orderId": o3["id"], "reason": "尺寸不合适申请退货"}, alice)
    check(s == 200 and rf["status"] == "PENDING", "买家对已支付订单申请退款")
    s, _ = act("refund.apply", {"orderId": o3["id"], "reason": "重复申请"}, alice)
    check(s == 400, "同一订单不可重复提交待处理退款")
    s, _ = act("refund.decide", {"id": rf["id"], "decision": "APPROVED"}, alice)
    check(s == 400, "买家不可审批退款")
    s, _ = act("refund.decide", {"id": rf["id"], "decision": "APPROVED"}, admin)
    check(s == 200, "管理员批准退款")
    s, _ = act("refund.decide", {"id": rf["id"], "decision": "REJECTED"}, admin)
    check(s == 400, "已处理退款不可重复审批（幂等防重）")
    s, order_after = act("order.detail", {"id": o3["id"]}, alice)
    check(s == 200 and order_after["status"] == "CANCELLED", "退款批准后订单置为 CANCELLED")
    s, rf_rel = req("GET", "/api/t_order/%d/refunds" % o3["id"], token=admin)
    check(s == 200 and isinstance(rf_rel, list) and len(rf_rel) >= 1, "订单→退款一对多关系端点可用")
    s, _ = act("review.create", {"productId": 1, "orderId": o3["id"], "rating": 3, "comment": "取消后不可评"}, alice)
    check(s == 400, "已取消订单不可评价")
    s, rflist = act("refund.list", {}, alice)
    check(s == 200 and rflist["total"] >= 1, "买家退款列表仅见本人申请")

    # 10. 多租户隔离 + 运营角色（列级敏感分层）
    s, ops_login = login("ops", "ops-pass-2027")
    check(s == 200 and "operator" in ops_login.get("roles", []), "运营角色 PBKDF2 登录成功")
    ops = ops_login["token"]
    s, ops_products = act("product.list", {}, ops)
    check(s == 200 and ops_products["total"] >= 10, "运营角色可全量查看商品（data:all）")
    check(all("costPriceCents" not in p for p in ops_products["products"]),
          "运营角色无 columns:all 仍看不到成本价（列级敏感分层）")
    check(req("GET", "/auth/users", token=ops)[0] == 403, "运营角色不可读取用户目录（非 admin 角色）")
    s, ops_create = act("product.create", {"sku": "SKU-OPS-1", "name": "运营新建商品", "category": "HOME",
                                            "price_cents": 9900, "stock": 5}, ops)
    check(s == 200, "运营角色可管理商品（data:all）")
    s, t2_login = login("t2admin", "t2admin-pass-2027")
    check(s == 200 and t2_login.get("tenantId") == "t2", "第二租户 t2 管理员登录成功")
    t2admin = t2_login["token"]
    s, t2_seed = act("shop.seedDemo", {}, t2admin)
    check(s == 200 and t2_seed["seeded"] == 10, "t2 租户独立种子 10 件商品")
    s, t2_list = act("product.list", {}, t2admin)
    check(s == 200 and t2_list["total"] == 10, "t2 商品目录仅本租户 10 件")
    check(all("costPriceCents" in p for p in t2_list["products"]), "t2 管理员可见成本价（columns:all）")
    s, alice_list = act("product.list", {}, alice)
    t1_ids = {p["id"] for p in alice_list["products"]}
    t2_ids = {p["id"] for p in t2_list["products"]}
    check(s == 200 and not (t1_ids & t2_ids) and len(t2_ids) == 10,
          "t1/t2 商品目录租户隔离（记录 ID 无交集）")
    s, t2buyer_login = login("t2buyer", "t2buyer-pass-2027")
    t2buyer = t2buyer_login["token"]
    s, t2_p = act("product.detail", {"id": t2_list["products"][0]["id"]}, t2buyer)
    t2_pid = t2_p["id"]
    check(act("cart.add", {"productId": t2_pid, "quantity": 1}, t2buyer)[0] == 200, "t2 买家加购本租户商品")
    s, t2_order = act("order.create", {"address": "t2 租户内测试地址"}, t2buyer)
    check(s == 200 and t2_order["status"] == "CREATED", "t2 买家下单成功")
    s, _ = act("order.pay", {"id": t2_order["id"]}, alice)
    check(s == 400, "t1 买家无法访问/支付 t2 订单（跨租户越权拒绝）")
    s, _ = act("product.detail", {"id": t2_pid}, alice)
    check(s == 400, "t1 买家无法查看 t2 租户商品（租户隔离）")

    # 11. 生产化订单生命周期：物流单号 / 超时自动关单 / 订单状态筛选与分页
    check(act("cart.add", {"productId": 1, "quantity": 1}, alice)[0] == 200, "为物流履约测试加购")
    s, o4 = act("order.create", {"address": "广州市天河区物流测试路 1 号"}, alice)
    check(s == 200 and o4["status"] == "CREATED", "创建订单四")
    oid4 = o4["id"]
    check(act("order.pay", {"id": oid4}, alice)[1]["status"] == "PAID", "订单四支付")
    s, shipped = act("order.ship", {"id": oid4, "trackingNo": "SF1234567890"}, admin)
    check(s == 200 and shipped["status"] == "SHIPPED" and shipped.get("trackingNo") == "SF1234567890",
          "发货携带物流单号并写入订单")
    s, _ = act("order.ship", {"id": oid4, "trackingNo": "SF1234567890"}, admin)
    check(s == 400, "重复发货被状态机拒绝")
    s, p1_stock_check = act("product.detail", {"id": 1}, alice)
    check(act("cart.add", {"productId": 1, "quantity": 1}, alice)[0] == 200, "为超时关单测试加购")
    s, o5 = act("order.create", {"address": "深圳市南山区超时测试路 2 号"}, alice)
    oid5 = o5["id"]
    s, p1_after_o5 = act("product.detail", {"id": 1}, alice)
    check(p1_after_o5["stock"] == p1_stock_check["stock"] - 1, "订单五下单扣减库存")
    s, closed = act("order.closeExpired", {"maxAgeSeconds": 0}, admin)
    check(s == 200 and oid5 in closed.get("orderIds", []), "超时关单任务关闭未支付订单")
    s, o5_after = act("order.detail", {"id": oid5}, alice)
    check(s == 200 and o5_after["status"] == "CANCELLED", "超时订单状态置为 CANCELLED")
    s, p1_restored_o5 = act("product.detail", {"id": 1}, alice)
    check(p1_restored_o5["stock"] == p1_stock_check["stock"], "超时关单释放已扣减库存")
    s, _ = act("order.closeExpired", {}, alice)
    check(s == 400, "买家不可执行超时关单任务")
    s, completed_only = act("order.myOrders", {"status": "COMPLETED"}, alice)
    check(s == 200 and completed_only["total"] == 1
          and all(o["status"] == "COMPLETED" for o in completed_only["orders"]),
          "我的订单按状态筛选")
    s, page1 = act("order.myOrders", {"pageNo": 1, "pageSize": 1}, alice)
    check(s == 200 and len(page1["orders"]) == 1 and page1["total"] >= 4,
          "我的订单分页返回单页且 total 为全量")
    s, page2 = act("order.myOrders", {"pageNo": 2, "pageSize": 1}, alice)
    check(s == 200 and len(page2["orders"]) == 1 and page2["orders"][0]["id"] != page1["orders"][0]["id"],
          "订单分页翻页返回不同记录")

    print("ALL_CHECKS_PASSED (%d assertions)" % COUNT)


if __name__ == "__main__":
    main()
