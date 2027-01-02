#!/usr/bin/env python3
"""高并发库存一致性压测（以电商系统验证框架 CAS 乐观锁 + 原子批量结算 + 用户运营面）。

场景：管理员通过 POST /auth/users 动态创建 M 个独立买家令牌，发放限量为 N 的商品，
M 个买家并发加购并抢购（每人限购 1 件），验证「成功下单数 == N」且「最终库存 == 0」，
无超卖、无重复扣减、无半截订单；同时验证用户目录热新增与登录审计。

用法：python concurrency_check.py [port] [host] [--buyers 24] [--stock 8]
"""
import concurrent.futures
import http.client
import json
import sys
import time

HOST = "127.0.0.1"
PORT = "18091"
BUYERS = 24
STOCK = 8
pos = []
i = 1
while i < len(sys.argv):
    a = sys.argv[i]
    if a == "--buyers" and i + 1 < len(sys.argv):
        BUYERS = int(sys.argv[i + 1]); i += 2; continue
    if a == "--stock" and i + 1 < len(sys.argv):
        STOCK = int(sys.argv[i + 1]); i += 2; continue
    if not a.startswith("--"):
        pos.append(a)
    i += 1
if pos:
    PORT = pos[0]
if len(pos) > 1:
    HOST = pos[1]
RUN_ID = str(int(time.time() * 1000))


def req(method, path, body=None, token=None):
    """使用 http.client 直连，避免系统 HTTP 代理对本地高并发连接的干扰。"""
    data = json.dumps(body).encode("utf-8") if body is not None else None
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    conn = http.client.HTTPConnection(HOST, int(PORT), timeout=30)
    try:
        conn.request(method, path, body=data, headers=h)
        resp = conn.getresponse()
        text = resp.read().decode("utf-8")
        try:
            return resp.status, (json.loads(text) if text else None)
        except ValueError:
            return resp.status, text
    finally:
        conn.close()


def login(u, p):
    return req("POST", "/auth/login", {"username": u, "password": p})[1]["token"]


def main():
    admin = login("admin", "admin-pass-2027")
    sku = "SKU-FLASH-" + RUN_ID
    s, prod = req("POST", "/actions/product.create", {
        "sku": sku, "name": "限量抢购商品", "category": "DIGITAL",
        "price_cents": 1000, "stock": STOCK}, admin)
    assert s == 200, "创建限购商品失败: %s %s" % (s, prod)
    pid = prod["id"]

    # 动态创建 BUYERS 个独立买家（验证用户管控运营面 + 热生效）
    s, base_users = req("GET", "/auth/users", token=admin)
    assert s == 200, "读取用户目录基线失败"
    base_count = len(base_users["users"])
    tokens = []
    for i in range(BUYERS):
        uid = "flash_%s_%d" % (RUN_ID, i)
        s, created = req("POST", "/auth/users", {
            "userId": uid, "tenantId": "t1", "roles": ["buyer"],
            "permissions": ["data:self"], "password": "flash-pass-2027"}, admin)
        assert s == 201, "动态创建买家失败: %s %s" % (s, created)
        tokens.append(req("POST", "/auth/login",
                          {"username": uid, "password": "flash-pass-2027"})[1]["token"])
    s, users = req("GET", "/auth/users", token=admin)
    assert s == 200 and len(users["users"]) == base_count + BUYERS, "用户目录热新增人数不符"

    # 并发加购 + 下单：每位买家独立购物车，竞争同一商品库存
    def buy(token):
        a = req("POST", "/actions/cart.add", {"productId": pid, "quantity": 1}, token)
        if a[0] != 200:
            return a
        return req("POST", "/actions/order.create", {"address": "并发压测收货地址"}, token)

    with concurrent.futures.ThreadPoolExecutor(max_workers=BUYERS) as pool:
        results = list(pool.map(buy, tokens))

    ok = [r for r in results if r[0] == 200]
    rejected = [r for r in results if r[0] == 400]
    unexpected = [r for r in results if r[0] not in (200, 400)]
    s, final = req("POST", "/actions/product.detail", {"id": pid}, tokens[0])
    final_stock = final["stock"] if s == 200 else -1
    order_ids = [r[1]["id"] for r in ok]
    unique_orders = len(set(order_ids)) == len(order_ids)

    print("CONCURRENCY_RESULT=" + json.dumps({
        "buyers": BUYERS, "stock": STOCK, "success": len(ok),
        "rejected": len(rejected), "unexpected": len(unexpected),
        "finalStock": final_stock, "uniqueOrders": unique_orders,
        "noOversell": len(ok) == STOCK and final_stock == 0
    }))
    assert len(ok) == STOCK, "成功下单数应等于库存 %d，实际 %d" % (STOCK, len(ok))
    assert final_stock == 0, "最终库存应为 0，实际 %d" % final_stock
    assert len(unexpected) == 0, "出现非预期状态码: %s" % unexpected
    assert unique_orders, "订单 ID 出现重复"
    print("CONCURRENCY_CHECK_ALL_PASSED")


if __name__ == "__main__":
    main()
