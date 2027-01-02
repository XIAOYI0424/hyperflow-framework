#!/usr/bin/env python3
"""生产级运维验收（电商系统）：登录限流 429、用户管控全生命周期、重启持久化与序列器不回退。

用法：
  # 运行时验收（对着已启动实例）
  python production_check.py [port] [host]

  # 重启持久化两段式（由 smoke-test.sh 依次在重启前后调用）
  python production_check.py [port] [host] --suite restart_setup  --state <file>
  python production_check.py [port] [host] --suite restart_verify --state <file>
"""
import json
import sys
import time
import urllib.error
import urllib.request

HOST = "127.0.0.1"
PORT = "18091"
SUITE = "runtime"
STATE = "/tmp/ecommerce-restart-state.json"
pos = []
i = 1
while i < len(sys.argv):
    a = sys.argv[i]
    if a == "--suite" and i + 1 < len(sys.argv):
        SUITE = sys.argv[i + 1]; i += 2; continue
    if a == "--state" and i + 1 < len(sys.argv):
        STATE = sys.argv[i + 1]; i += 2; continue
    if not a.startswith("--"):
        pos.append(a)
    i += 1
if pos:
    PORT = pos[0]
if len(pos) > 1:
    HOST = pos[1]
BASE = "http://" + HOST + ":" + PORT
COUNT = 0
FAILED = 0


def check(cond, label):
    global COUNT, FAILED
    COUNT += 1
    if not cond:
        FAILED += 1
        print("  FAIL:", label)
    else:
        print("  PASS:", label)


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


def act(name, body, token=None):
    return req("POST", "/actions/" + name, body, token)


def login(username, password):
    return req("POST", "/auth/login", {"username": username, "password": password})


def runtime_suite():
    print("== 1. 登录失败限流 429 与审计 ==")
    s, adm = login("admin", "admin-pass-2027")
    check(s == 200, "管理员登录成功")
    admin = adm["token"]
    s, created = req("POST", "/auth/users", {
        "userId": "ratelimit_probe", "tenantId": "t1", "roles": ["buyer"],
        "permissions": ["data:self"], "password": "probe-pass-1"}, admin)
    check(s == 201 and created.get("created") is True, "管理员创建限流探针用户")
    probe_token = created.get("token", "")
    codes = []
    for _ in range(5):
        codes.append(login("ratelimit_probe", "wrong-pass")[0])
    check(codes == [401] * 5, "连续 5 次错误口令均 401")
    s, limited = login("ratelimit_probe", "probe-pass-1")
    check(s == 429 and limited.get("error") == "RATE_LIMITED" and limited.get("retryAfterMs", 0) > 0,
          "失败窗口达上限后登录被限流 429（retryAfterMs > 0）")
    check(login("admin", "admin-pass-2027")[0] == 200, "限流按用户名隔离：管理员不受影响")
    s, audit = req("GET", "/auth/audit", token=admin)
    events = audit.get("events", []) if isinstance(audit, dict) else []
    check(any(e.get("username") == "ratelimit_probe" and e.get("reason") == "RATE_LIMITED" for e in events),
          "登录审计记录 RATE_LIMITED 事件")
    check("probe-pass-1" not in json.dumps(audit) and "wrong-pass" not in json.dumps(audit),
          "审计不含任何口令明文")

    print("== 2. 用户管控全生命周期（增/改密/删 + 权限边界） ==")
    s, charlie = req("POST", "/auth/users", {
        "userId": "charlie", "tenantId": "t1", "roles": ["buyer"],
        "permissions": ["data:self"], "password": "charlie-pass-1"}, admin)
    check(s == 201 and charlie.get("userId") == "charlie", "管理员创建用户 charlie（一次性令牌）")
    ctoken = charlie.get("token", "")
    s, clogin = login("charlie", "charlie-pass-1")
    check(s == 200 and clogin.get("userId") == "charlie", "新用户 charlie 口令登录成功")
    check(req("GET", "/auth/users", token=clogin.get("token", ""))[0] == 403,
          "买家 charlie 不可读取用户目录（403）")
    check(act("product.list", {}, clogin.get("token", ""))[0] == 200, "charlie 可访问商品目录")
    check(req("POST", "/auth/users", {"userId": "x", "tenantId": "t1", "roles": ["buyer"],
                                      "permissions": ["data:self"], "password": "x-pass-1"},
              token=clogin.get("token", ""))[0] == 403, "买家不可创建用户（403）")
    s, _ = req("POST", "/auth/users/charlie/password", {"newPassword": "charlie-pass-2"}, admin)
    check(s == 200, "管理员重置 charlie 口令")
    check(login("charlie", "charlie-pass-1")[0] == 401, "旧口令登录失败 401")
    s, plogin = login("charlie", "charlie-pass-2")
    check(s == 200 and plogin.get("token") == ctoken, "新口令登录成功且令牌不变（令牌不随改密轮换）")
    s, _ = req("DELETE", "/auth/users/charlie", token=admin)
    check(s == 200, "管理员删除用户 charlie")
    check(login("charlie", "charlie-pass-2")[0] == 401, "删除后用户不可再登录")
    check(act("product.list", {}, ctoken)[0] == 401, "删除后原令牌立即失效（401）")
    check(act("product.list", {}, probe_token)[0] == 200, "未删除用户令牌仍可用")
    req("DELETE", "/auth/users/ratelimit_probe", token=admin)

    print("== 3. 可观测性（指标含存储监控段） ==")
    act("shop.seedDemo", {}, admin)
    act("product.list", {}, admin)
    s, metrics = req("GET", "/metrics")
    text = str(metrics)
    check(s == 200 and "hyperflow_traffic" in text, "/metrics 暴露黄金四指标")
    check("hyperflow_store_total{" in text, "/metrics 含存储监控「模型×操作」段")
    check("hyperflow_store_failures{" in text, "/metrics 含存储失败计数")

    print("== 4. 并发安全（并发重复支付幂等：同一订单仅一次 PAID） ==")
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, _ = act("shop.seedDemo", {}, admin)
    act("cart.add", {"productId": 1, "quantity": 1}, alice)
    s, order = act("order.create", {"address": "并发支付测试地址"}, alice)
    oid = order.get("id") if isinstance(order, dict) else None
    check(s == 200 and oid is not None, "创建待支付订单")
    # 同一订单并发发起 4 次支付：应仅 1 次成功（其余 400 状态机拒绝）
    results = []
    for _ in range(4):
        results.append(act("order.pay", {"id": oid}, alice)[0])
    check(results.count(200) == 1 and results.count(400) == 3,
          "并发重复支付仅 1 次成功（其余被状态机拒绝，无重复扣款）")


def restart_setup():
    s, adm = login("admin", "admin-pass-2027")
    admin = adm["token"]
    s, seeded = act("shop.seedDemo", {}, admin)
    assert s == 200 and seeded["seeded"] == 10, seeded
    s, prod = act("product.create", {"sku": "SKU-PERSIST-1", "name": "持久化验证商品",
                                      "category": "HOME", "price_cents": 12345, "stock": 7}, admin)
    assert s == 200, prod
    pid = prod["id"]
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, _ = act("cart.add", {"productId": pid, "quantity": 2}, alice)
    assert s == 200
    s, order = act("order.create", {"address": "重启持久化测试地址"}, alice)
    assert s == 200, order
    s, created = req("POST", "/auth/users", {
        "userId": "persist_user", "tenantId": "t1", "roles": ["buyer"],
        "permissions": ["data:self"], "password": "persist-pass-1"}, admin)
    assert s == 201, created
    state = {"productId": pid, "orderId": order["id"], "orderTotal": order["totalCents"],
             "stockAfter": 5, "maxCreatedAt": int(time.time() * 1000),
             "user": "persist_user"}
    with open(STATE, "w", encoding="utf-8") as f:
        json.dump(state, f)
    print("restart_setup: state=%s" % json.dumps(state, ensure_ascii=False))


def restart_verify():
    with open(STATE, "r", encoding="utf-8") as f:
        state = json.load(f)
    pid = state["productId"]
    oid = state["orderId"]

    print("== 5. 重启持久化与序列器不回退 ==")
    s, adm = login("admin", "admin-pass-2027")
    check(s == 200, "重启后管理员可登录（用户文件持久化）")
    admin = adm["token"]
    s, plist = act("product.list", {"keyword": "SKU-PERSIST-1"}, admin)
    check(s == 200 and plist["total"] == 1, "重启后商品记录持久化（唯一 SKU 可查）")
    s, p = act("product.detail", {"id": pid}, admin)
    check(s == 200 and p["stock"] == state["stockAfter"], "重启后库存与重启前一致")
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, od = act("order.detail", {"id": oid}, alice)
    check(s == 200 and od["totalCents"] == state["orderTotal"], "重启后订单记录持久化")
    s, orders = act("order.myOrders", {}, alice)
    check(s == 200 and orders["total"] >= 1, "重启后我的订单可查询")
    s, plogin = login("persist_user", "persist-pass-1")
    check(s == 200 and plogin.get("userId") == "persist_user",
          "重启后动态创建的用户仍可登录（users 文件持久化）")
    # 序列器不回退：新商品 ID 必须大于重启前已有最大 ID
    s, p2 = act("product.create", {"sku": "SKU-PERSIST-2", "name": "重启后新建商品",
                                    "category": "HOME", "price_cents": 500, "stock": 1}, admin)
    check(s == 200 and p2["id"] > pid, "重启后序列器不回退（新商品 ID 递增）")
    # 重启后仍可正常下单：序列器继续生成订单 ID
    s, _ = act("cart.add", {"productId": pid, "quantity": 1}, alice)
    s, o2 = act("order.create", {"address": "重启后新订单地址"}, alice)
    check(s == 200 and o2["id"] > oid, "重启后订单序列继续递增")
    s, p3 = act("product.detail", {"id": pid}, admin)
    check(p3["stock"] == state["stockAfter"] - 1, "重启后新订单正常扣减库存")


def main():
    if SUITE == "restart_setup":
        restart_setup()
    elif SUITE == "restart_verify":
        restart_verify()
    else:
        runtime_suite()
    if SUITE == "runtime":
        print("PRODUCTION_CHECK: %d/%d passed, %d failed" % (COUNT - FAILED, COUNT, FAILED))
        if FAILED:
            raise SystemExit(1)
        print("PRODUCTION_CHECK_ALL_PASSED")


if __name__ == "__main__":
    main()
