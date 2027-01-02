#!/usr/bin/env python3
"""HyperFlow 框架能力全景验收（以在线答题系统为业务载体）。

与 smoke_check.py（业务闭环）分工：逐项验证框架底座能力并按 9 大能力组输出结构化结果。
用法：python framework_check.py [port] [host] [--json]
"""
import json
import sys
import urllib.error
import urllib.request

HOST = "127.0.0.1"
PORT = "18090"
AS_JSON = "--json" in sys.argv
pos = [a for a in sys.argv[1:] if not a.startswith("--")]
if pos:
    PORT = pos[0]
if len(pos) > 1:
    HOST = pos[1]
BASE = "http://" + HOST + ":" + PORT
GROUPS = []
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
    print("  PASS:" if ok else "  FAIL:", label)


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


def main():
    # 1. 认证与动态身份
    group("1. 认证与动态身份（PBKDF2 / fail-closed / 审计）")
    check(act("exam.list", {})[0] == 401, "未认证全站 401 fail-closed")
    check(login("teacher", "wrong")[0] == 401, "错误口令登录 401")
    check(login("ghost", "x")[0] == 401, "未知用户登录 401")
    s, tl = login("teacher", "teacher-pass-2027")
    check(s == 200 and "teacher" in tl.get("roles", []), "教师 PBKDF2 登录成功")
    teacher = tl["token"]
    s, al = login("alice", "alice-pass-2027")
    check(s == 200 and "student" in al.get("roles", []), "学生 alice 登录成功")
    alice = al["token"]
    s, bl = login("bob", "bob-pass-2027")
    check(s == 200, "学生 bob 登录成功")
    bob = bl["token"]
    s, asl = login("assistant", "proctor-pass-2027")
    check(s == 200 and "assistant" in asl.get("roles", []), "助教登录成功")
    assistant = asl["token"]
    s, ad = login("admin", "admin-pass-2027")
    check(s == 200 and "admin" in ad.get("roles", []), "管理员登录成功")
    admin = ad["token"]
    check(req("GET", "/auth/users")[0] == 401, "用户目录无令牌 401")
    check(req("GET", "/auth/users", token=alice)[0] == 403, "学生读用户目录 403")
    s, users = req("GET", "/auth/users", token=admin)
    check(s == 200 and len(users.get("users", [])) == 7, "管理员读取用户目录 7 人")
    check(all("passwordHash" not in u and "token" not in u for u in users["users"]),
          "用户摘要不回显口令哈希与令牌")
    s, audit = req("GET", "/auth/audit", token=admin)
    check(s == 200 and len(audit.get("events", [])) >= 3, "登录审计可查（含成功与失败事件）")
    check("teacher-pass-2027" not in json.dumps(audit), "审计不含口令明文")

    # 2. 授权与身份来源铁律（H1 防伪造头）
    group("2. 授权与身份来源铁律（H1 防身份伪造）")
    s, _ = act("quiz.seedDemo", {}, teacher)
    check(s == 200, "教师执行种子初始化")
    s, forged = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "伪造头测试题干",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, teacher,
        {"X-User-Id": "bob", "X-Data-Perm": "self", "X-Roles": "student"})
    check(s == 200, "教师携带伪造降级头仍按令牌身份判定（不被降级）")
    s, _ = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "学生伪造提权",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, alice,
        {"X-User-Id": "teacher", "X-Data-Perm": "all", "X-Column-Perm": "all", "X-Roles": "teacher"})
    check(s == 400, "学生伪造教职头无效（身份唯一来源为令牌）")
    s, _ = act("question.list", {}, alice, {"X-Data-Perm": "all", "X-Column-Perm": "all"})
    check(s == 400, "学生伪造 data:all/columns:all 仍不可读取带答案题库")
    s, _ = act("exam.stats", {}, alice, {"X-User-Id": "teacher", "X-Roles": "teacher"})
    check(s == 400, "学生伪造教师头不可查看全站统计")

    # 3. 声明式元数据 / 字段规则 / 列级敏感脱敏
    group("3. 声明式元数据 / 字段规则 / 敏感字段列级脱敏")
    s, bank = act("question.list", {}, teacher)
    check(s == 200 and bank["total"] == 9, "教师题库含 8 示例 + 1 伪造头测试题")
    check(all("answer" in q for q in bank["questions"]), "教师(columns:all)可见答案")
    s, abank = act("question.list", {}, assistant)
    check(s == 200 and abank["total"] == 9 and all("answer" not in q for q in abank["questions"]),
          "助教(data:all 无 columns:all)看不到敏感答案")
    s, _ = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "非法答案",
        "options": ["A项", "B项"], "answer": "D", "score": 5}, teacher)
    check(s == 400, "答案超出选项范围 400")
    s, _ = act("question.create", {
        "type": "BAD", "category": "Java", "difficulty": "EASY", "stem": "非法题型题干",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, teacher)
    check(s == 400, "非法题型被 400 拒绝")
    s, _ = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "x",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, teacher)
    check(s == 400, "题干过短被校验拦截")
    s, err = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "合法题目测试",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, teacher)
    check(s == 200, "合法题目创建成功")
    s, _ = act("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "非法分值",
        "options": ["A项", "B项"], "answer": "A", "score": 0}, teacher)
    check(s == 400 and isinstance(_, dict) and "error" in _, "结构化错误体 {\"error\",...}（规则违规）")

    # 4. 批量原子写（事务语义）
    group("4. 批量原子写（batch 事务语义）")
    s, imp = act("question.import", {"questions": [
        {"type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "批量题一",
         "options": ["A项", "B项"], "answer": "A", "score": 10},
        {"type": "JUDGE", "category": "Java", "difficulty": "EASY", "stem": "批量题二判断",
         "options": [], "answer": "T", "score": 5}]}, teacher)
    check(s == 200 and imp["imported"] == 2, "批量导入 2 题原子提交")
    s, _ = act("question.import", {"questions": [
        {"type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "批量题三",
         "options": ["A项", "B项"], "answer": "A", "score": 10},
        {"type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "批量坏题",
         "options": ["A项", "B项"], "answer": "Z", "score": 10}]}, teacher)
    check(s == 400, "批次内非法题目拒绝整个批次")
    s, after = act("question.list", {"keyword": "批量题三"}, teacher)
    check(s == 200 and after["total"] == 0, "失败批次整体回滚，无半截写入")

    # 5. 查询下推 / 排序 / 关系端点
    group("5. 受治理查询（筛选/排序/分页）与关系端点")
    s, exam = act("exam.create", {
        "title": "框架验收试卷", "description": "framework_check", "questionIds": [
            bank["questions"][0]["id"], bank["questions"][1]["id"]],
        "durationMinutes": 20, "publish": True}, teacher)
    exam_id = exam["id"]
    check(s == 200 and exam["status"] == "PUBLISHED", "教师组卷并发布")
    s, st = act("exam.start", {"examId": exam_id}, alice)
    check(s == 200 and len(st["questions"]) == 2 and all("answer" not in q for q in st["questions"]),
          "开始答题不泄漏答案")
    attempt_alice = st["attemptId"]
    s, st_b = act("exam.start", {"examId": exam_id}, bob)
    attempt_bob = st_b["attemptId"]
    check(s == 200 and attempt_bob != attempt_alice, "不同学生答卷相互独立")
    s, rel = req("GET", "/api/t_exam/%d/attempts" % exam_id, token=teacher)
    check(s == 200 and isinstance(rel, list) and len(rel) == 2, "一对多关系端点返回该试卷 2 份答卷")
    s, elist = act("exam.list", {}, alice)
    check(s == 200 and any(e["id"] == exam_id for e in elist["exams"]), "exam.list 返回已发布试卷")
    s, pg = act("exam.myAttempts", {"pageNo": 1, "pageSize": 1}, alice)
    check(s == 200 and len(pg["attempts"]) == 1 and pg["total"] >= 1, "我的答卷分页返回单页且 total 为全量")

    # 6. CAS 乐观锁 / 原子提交 / 归属隔离
    group("6. CAS 乐观锁 / 归属隔离 / 幂等提交")
    s, _ = act("exam.submit", {"attemptId": attempt_alice, "answers": {}}, bob)
    check(s == 400, "bob 不可提交 alice 答卷（归属隔离）")
    s, _ = act("exam.result", {"attemptId": attempt_alice}, bob)
    check(s == 400, "bob 不可查看 alice 答卷结果")
    s, sub1 = act("exam.submit", {"attemptId": attempt_alice, "answers": {}}, alice)
    check(s == 200 and sub1["score"] == 0, "alice 提交空答案 0 分")
    s, sub2 = act("exam.submit", {"attemptId": attempt_alice, "answers": {}}, alice)
    check(s == 200 and sub2["score"] == sub1["score"] and sub2["attemptId"] == sub1["attemptId"],
          "重复提交已判分答卷幂等返回原结果")
    s, st_new = act("exam.start", {"examId": exam_id}, alice)
    check(s == 200 and st_new["attemptId"] != attempt_alice, "已判分后可再次开始新答卷（新 attemptId）")

    # 7. 可观测性
    group("7. 可观测性（/metrics + 存储监控 + /health + /openapi.json）")
    s, live = req("GET", "/health/live")
    check(s == 200 and live.get("status") == "UP", "/health/live UP")
    s, ready = req("GET", "/health/ready")
    check(s == 200 and ready.get("status") == "READY", "/health/ready READY")
    s, metrics = req("GET", "/metrics")
    text = str(metrics)
    check(s == 200 and "hyperflow_traffic" in text, "/metrics 黄金四指标（traffic）")
    check("hyperflow_errors" in text and "hyperflow_p99_ms" in text, "/metrics 含 errors / p99")
    check("hyperflow_store_total{" in text and "hyperflow_store_failures{" in text,
          "/metrics 含存储监控「模型×操作」段")
    s, openapi = req("GET", "/openapi.json")
    check(s == 200 and "components" in openapi and len(openapi["components"]["schemas"]) == 3,
          "/openapi.json 自动生成 3 个模型 schema")
    exam_schema = openapi["components"]["schemas"]["Exam"]
    check("attempts" in [r["name"] for r in exam_schema.get("x-relations", [])], "OpenAPI x-relations 含 attempts")
    check("answer" in openapi["components"]["schemas"]["Question"]["properties"]
          or "x-sensitive" in json.dumps(openapi["components"]["schemas"]["Question"]),
          "OpenAPI Question schema 暴露敏感字段元数据")

    # 8. 静态站点 / 安全边界 / 稳定性管道
    group("8. 静态站点 / 安全边界 / 稳定性管道")
    s, page = req("GET", "/quiz/")
    check(s == 200 and "HyperFlow" in str(page), "静态答题页面托管可用")
    s, _ = req("GET", "/quiz/../users.json", token=admin)
    check(s in (400, 403, 404), "静态站点路径穿越被拦截")
    s, _ = act("exam.list", {}, alice, {"X-Request-Id": "quiz-fw-1", "X-Trace-Id": "quiz-fw-trace-1"})
    check(s == 200, "X-Request-Id / X-Trace-Id 稳定性管道头透传正常")
    codes = [act("exam.list", {}, alice)[0] for _ in range(20)]
    check(all(c == 200 for c in codes), "连续 20 次受治理请求全部 200")

    # 9. 幂等重放（X-Request-Id 防重复提交）
    group("9. 幂等重放（IdempotencyStage 按 X-Request-Id 防重）")
    s, st2 = act("exam.start", {"examId": exam_id}, alice)
    att = st2["attemptId"]
    headers = {"X-Request-Id": "quiz-fw-submit-1001"}
    s1, r1 = act("exam.submit", {"attemptId": att, "answers": {}}, alice, headers)
    s2, r2 = act("exam.submit", {"attemptId": att, "answers": {}}, alice, headers)
    check(s1 == 200 and s2 == 200 and r1["attemptId"] == r2["attemptId"] and r1["score"] == r2["score"],
          "相同 X-Request-Id 重复提交幂等返回相同结果")
    s, r3 = act("exam.submit", {"attemptId": att, "answers": {}}, alice,
                {"X-Request-Id": "quiz-fw-submit-2002"})
    check(s == 200 and r3["score"] == r1["score"], "不同 X-Request-Id 提交已判分答卷仍幂等（业务层防重）")
    s, st3 = act("exam.start", {"examId": exam_id}, alice, {"X-Request-Id": "quiz-fw-start-3001"})
    att3 = st3["attemptId"]
    s, r4 = act("exam.submit", {
        "attemptId": att3, "answers": {str(bank["questions"][0]["id"]): bank["questions"][0]["answer"]}}, alice)
    check(s == 200 and r4["correctCount"] == 1 and r4["score"] == bank["questions"][0]["score"],
          "部分答对按题给分")

    print("\n=== HyperFlow 答题系统框架能力全景验收 ===")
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
