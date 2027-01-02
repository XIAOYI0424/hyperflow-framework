#!/usr/bin/env python3
"""在线答题系统生产运维验收：登录失败限流 429 + 审计、用户管控生命周期、/metrics 存储监控段、
以及重启持久化两段式（--suite restart_setup / restart_verify）。

用法：
  python production_check.py [port] [host]
  python production_check.py [port] [host] --suite restart_setup  --state <file>
  python production_check.py [port] [host] --suite restart_verify --state <file>
"""
import json
import sys
import urllib.error
import urllib.request

HOST = "127.0.0.1"
PORT = "18090"
SUITE = "runtime"
STATE = "/tmp/quiz-restart-state.json"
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
    if cond:
        print("  PASS:", label)
    else:
        FAILED += 1
        print("  FAIL:", label)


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
    return req("POST", "/actions/" + name, body or {}, token, headers)


def login(username, password):
    return req("POST", "/auth/login", {"username": username, "password": password})


def runtime_suite():
    print("== 1. 登录失败限流 429 与审计 ==")
    s, adm = login("admin", "admin-pass-2027")
    check(s == 200, "管理员登录成功")
    admin = adm["token"]
    s, created = req("POST", "/auth/users", {
        "userId": "rl_probe", "tenantId": "t1", "roles": ["student"],
        "permissions": ["data:self"], "password": "probe-pass-1"}, admin)
    check(s == 201 and created.get("created") is True, "管理员创建限流探针用户")
    codes = [login("rl_probe", "wrong")[0] for _ in range(5)]
    check(codes == [401] * 5, "连续 5 次错误口令均 401")
    s, limited = login("rl_probe", "probe-pass-1")
    check(s == 429 and limited.get("error") == "RATE_LIMITED" and limited.get("retryAfterMs", 0) > 0,
          "失败窗口达上限后登录被限流 429（retryAfterMs > 0）")
    check(login("admin", "admin-pass-2027")[0] == 200, "限流按用户名隔离：管理员不受影响")
    s, audit = req("GET", "/auth/audit", token=admin)
    events = audit.get("events", []) if isinstance(audit, dict) else []
    check(any(e.get("username") == "rl_probe" and e.get("reason") == "RATE_LIMITED" for e in events),
          "登录审计记录 RATE_LIMITED 事件")
    check("probe-pass-1" not in json.dumps(audit) and "wrong" not in json.dumps(audit),
          "审计不含口令明文")

    print("== 2. 用户管控全生命周期 ==")
    s, charlie = req("POST", "/auth/users", {
        "userId": "charlie", "tenantId": "t1", "roles": ["student"],
        "permissions": ["data:self"], "password": "charlie-pass-1"}, admin)
    check(s == 201 and charlie.get("userId") == "charlie", "管理员创建学生用户 charlie")
    ctoken = charlie.get("token", "")
    s, clogin = login("charlie", "charlie-pass-1")
    check(s == 200 and clogin.get("userId") == "charlie", "charlie 口令登录成功")
    check(req("GET", "/auth/users", token=ctoken)[0] == 403, "学生不可读取用户目录（403）")
    check(act("exam.list", {}, ctoken)[0] == 200, "charlie 可访问已发布试卷列表")
    check(req("POST", "/auth/users", {"userId": "x", "tenantId": "t1", "roles": ["student"],
                                      "permissions": ["data:self"], "password": "x-pass-1"},
              token=ctoken)[0] == 403, "学生不可创建用户（403）")
    s, _ = req("POST", "/auth/users/charlie/password", {"newPassword": "charlie-pass-2"}, admin)
    check(s == 200, "管理员重置 charlie 口令")
    check(login("charlie", "charlie-pass-1")[0] == 401, "旧口令登录失败 401")
    s, plogin = login("charlie", "charlie-pass-2")
    check(s == 200 and plogin.get("token") == ctoken, "新口令登录成功且令牌不变")
    s, _ = req("DELETE", "/auth/users/charlie", token=admin)
    check(s == 200, "管理员删除用户 charlie")
    check(login("charlie", "charlie-pass-2")[0] == 401, "删除后不可再登录")
    check(act("exam.list", {}, ctoken)[0] == 401, "删除后原令牌立即失效（401）")
    req("DELETE", "/auth/users/rl_probe", token=admin)

    print("== 3. 可观测性（/metrics 存储监控段） ==")
    s, tl = login("teacher", "teacher-pass-2027")
    teacher = tl["token"]
    act("quiz.seedDemo", {}, teacher)
    act("question.list", {}, teacher)
    s, metrics = req("GET", "/metrics")
    text = str(metrics)
    check(s == 200 and "hyperflow_traffic" in text, "/metrics 暴露黄金四指标")
    check("hyperflow_store_total{" in text, "/metrics 含存储监控「模型×操作」段")
    check("hyperflow_store_failures{" in text, "/metrics 含存储失败计数")

    print("== 4. 幂等与越权边界 ==")
    s, bank = act("question.list", {}, teacher)
    q = bank["questions"][0]
    s, exam = act("exam.create", {
        "title": "运维验收试卷", "questionIds": [q["id"]], "durationMinutes": 10, "publish": True}, teacher)
    check(s == 200, "创建并发布运维验收试卷")
    exam_id = exam["id"]
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, st = act("exam.start", {"examId": exam_id}, alice)
    check(s == 200, "alice 开始答题")
    att = st["attemptId"]
    payload = {str(q["id"]): q["answer"]}
    headers = {"X-Request-Id": "prod-idem-submit-1"}
    s1, r1 = act("exam.submit", {"attemptId": att, "answers": payload}, alice, headers)
    s2, r2 = act("exam.submit", {"attemptId": att, "answers": payload}, alice, headers)
    check(s1 == 200 and s2 == 200 and r1["score"] == q["score"] and r2["score"] == r1["score"],
          "相同 X-Request-Id 重复交卷幂等返回相同结果")
    s, res = act("exam.result", {"attemptId": att}, teacher)
    check(s == 200 and res["score"] == q["score"], "教师可查看学生已判分答卷结果")


def restart_setup():
    s, tl = login("teacher", "teacher-pass-2027")
    teacher = tl["token"]
    s, seeded = act("quiz.seedDemo", {}, teacher)
    assert s == 200 and seeded["seeded"] == 8, seeded
    s, created = act("question.create", {
        "type": "JUDGE", "category": "持久化", "difficulty": "EASY",
        "stem": "重启持久化验证题：Java 支持多线程。", "options": [], "answer": "T", "score": 7}, teacher)
    assert s == 200, created
    qid = created["id"]
    s, exam = act("exam.create", {
        "title": "重启持久化试卷", "questionIds": [qid], "durationMinutes": 10, "publish": True}, teacher)
    assert s == 200, exam
    eid = exam["id"]
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, st = act("exam.start", {"examId": eid}, alice)
    assert s == 200, st
    att = st["attemptId"]
    s, sub = act("exam.submit", {"attemptId": att, "answers": {str(qid): "T"}}, alice)
    assert s == 200 and sub["score"] == 7, sub
    s, adm = login("admin", "admin-pass-2027")
    admin = adm["token"]
    s, created_user = req("POST", "/auth/users", {
        "userId": "persist_student", "tenantId": "t1", "roles": ["student"],
        "permissions": ["data:self"], "password": "persist-pass-1"}, admin)
    assert s == 201, created_user
    state = {"questionId": qid, "examId": eid, "attemptId": att, "score": 7}
    with open(STATE, "w", encoding="utf-8") as f:
        json.dump(state, f)
    print("restart_setup: state=%s" % json.dumps(state))


def restart_verify():
    with open(STATE, "r", encoding="utf-8") as f:
        state = json.load(f)
    qid, eid, att = state["questionId"], state["examId"], state["attemptId"]
    print("== 5. 重启持久化与序列器不回退 ==")
    s, tl = login("teacher", "teacher-pass-2027")
    check(s == 200, "重启后教师可登录（用户文件持久化）")
    teacher = tl["token"]
    s, bank = act("question.list", {}, teacher)
    check(s == 200 and any(q["id"] == qid for q in bank["questions"]), "重启后题目持久化")
    s, elist = act("exam.list", {}, teacher)
    check(s == 200 and any(e["id"] == eid for e in elist["exams"]), "重启后试卷持久化")
    s, al = login("alice", "alice-pass-2027")
    alice = al["token"]
    s, res = act("exam.result", {"attemptId": att}, alice)
    check(s == 200 and res["score"] == state["score"], "重启后答卷与成绩持久化")
    s, mine = act("exam.myAttempts", {}, alice)
    check(s == 200 and any(a["attemptId"] == att for a in mine["attempts"]), "重启后我的答卷可查询")
    s, pl = login("persist_student", "persist-pass-1")
    check(s == 200 and pl.get("userId") == "persist_student", "重启后动态创建用户仍可登录")
    s, newq = act("question.create", {
        "type": "JUDGE", "category": "持久化", "difficulty": "EASY",
        "stem": "重启后新建题目：序列器不回退。", "options": [], "answer": "F", "score": 5}, teacher)
    check(s == 200 and newq["id"] > qid, "重启后序列器不回退（新题 ID 递增）")
    s, new_exam = act("exam.create", {
        "title": "重启后新试卷", "questionIds": [newq["id"]], "durationMinutes": 5, "publish": True}, teacher)
    check(s == 200 and new_exam["id"] > eid, "重启后试卷序列继续递增")
    s, st = act("exam.start", {"examId": new_exam["id"]}, alice)
    check(s == 200 and st["attemptId"] > att, "重启后答卷序列继续递增")


def main():
    if SUITE == "restart_setup":
        restart_setup()
    elif SUITE == "restart_verify":
        restart_verify()
    else:
        runtime_suite()
        print("PRODUCTION_CHECK: %d/%d passed, %d failed" % (COUNT - FAILED, COUNT, FAILED))
        if FAILED:
            raise SystemExit(1)
        print("PRODUCTION_CHECK_ALL_PASSED")


if __name__ == "__main__":
    main()
