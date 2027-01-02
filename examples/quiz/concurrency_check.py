#!/usr/bin/env python3
"""在线答题系统并发一致性验证：并发开考只生成一份进行中答卷、并发交卷结果一致、
多学生并发作答互不干扰、重考限制在并发下不被绕过。

用法：python concurrency_check.py [port] [host] [--students 12]
"""
import concurrent.futures
import http.client
import json
import sys
import time

HOST = "127.0.0.1"
PORT = "18090"
STUDENTS = 12
pos = []
i = 1
while i < len(sys.argv):
    a = sys.argv[i]
    if a == "--students" and i + 1 < len(sys.argv):
        STUDENTS = int(sys.argv[i + 1]); i += 2; continue
    if not a.startswith("--"):
        pos.append(a)
    i += 1
if pos:
    PORT = pos[0]
if len(pos) > 1:
    HOST = pos[1]
RUN_ID = str(int(time.time() * 1000))
COUNT = 0
FAILED = 0


def req(method, path, body=None, token=None):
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


def act(name, body=None, token=None):
    return req("POST", "/actions/" + name, body or {}, token)


def login(u, p):
    return req("POST", "/auth/login", {"username": u, "password": p})


def check(cond, label):
    global COUNT, FAILED
    COUNT += 1
    if cond:
        print("  PASS:", label)
    else:
        FAILED += 1
        print("  FAIL:", label)


def main():
    _, tl = login("teacher", "teacher-pass-2027")
    teacher = tl["token"]
    _, ad = login("admin", "admin-pass-2027")
    admin = ad["token"]
    _, al = login("alice", "alice-pass-2027")
    alice = al["token"]

    s, seeded = act("quiz.seedDemo", {}, teacher)
    assert s == 200, seeded
    s, bank = act("question.list", {}, teacher)
    qs = bank["questions"]
    q1, q2 = qs[0], qs[1]
    answers = {str(q1["id"]): q1["answer"], str(q2["id"]): q2["answer"]}
    total = q1["score"] + q2["score"]

    s, exam = act("exam.create", {
        "title": "并发交卷验证试卷 " + RUN_ID, "questionIds": [q1["id"], q2["id"]],
        "durationMinutes": 30, "publish": True}, teacher)
    assert s == 200, exam
    exam_id = exam["id"]

    # 1. 同一学生并发 8 次开始同一试卷：只应生成一份进行中答卷（resumed 复用同一 attemptId）
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        starts = list(pool.map(lambda _: act("exam.start", {"examId": exam_id}, alice), range(8)))
    ids = {r[1].get("attemptId") for r in starts if r[0] == 200}
    codes = [r[0] for r in starts]
    check(all(c == 200 for c in codes) and len(ids) == 1,
          "并发 8 次开考均返回同一 attemptId（互斥锁防重复建卷）")
    attempt = next(iter(ids))
    _, mine = act("exam.myAttempts", {}, alice)
    alice_attempts = [a for a in mine["attempts"] if a["examId"] == exam_id]
    check(mine["total"] == 1 and len(alice_attempts) == 1, "并发开考后数据库仅 1 份答卷")

    # 2. 同一答卷并发 8 次提交：结果一致、仅一次 GRADED
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        submits = list(pool.map(
            lambda _: act("exam.submit", {"attemptId": attempt, "answers": answers}, alice), range(8)))
    scores = {r[1].get("score") for r in submits if r[0] == 200}
    scodes = [r[0] for r in submits]
    check(all(c == 200 for c in scodes) and scores == {total},
          "并发 8 次交卷均成功且得分一致为满分（CAS 乐观锁防覆盖）")
    s, res = act("exam.result", {"attemptId": attempt}, alice)
    check(s == 200 and res["score"] == total and res["correctCount"] == 2, "最终判分结果稳定满分")

    # 3. 多学生并发作答同一试卷：互不干扰，全部满分，排行榜计入
    students = []
    for i in range(STUDENTS):
        uid = "cc_%s_%d" % (RUN_ID, i)
        s, created = req("POST", "/auth/users", {
            "userId": uid, "tenantId": "t1", "roles": ["student"],
            "permissions": ["data:self"], "password": "cc-pass-2027"}, admin)
        assert s == 201, created
        _, li = login(uid, "cc-pass-2027")
        students.append(li["token"])

    def one_student(token):
        s1, st = act("exam.start", {"examId": exam_id}, token)
        if s1 != 200:
            return (s1, None)
        s2, sub = act("exam.submit", {"attemptId": st["attemptId"], "answers": answers}, token)
        return (s2, sub.get("score") if isinstance(sub, dict) else None)

    with concurrent.futures.ThreadPoolExecutor(max_workers=STUDENTS) as pool:
        results = list(pool.map(one_student, students))
    check(all(r[0] == 200 and r[1] == total for r in results),
          "多学生并发作答全部满分（%d 人）" % STUDENTS)
    s, rk = act("exam.ranking", {"examId": exam_id, "limit": 100}, teacher)
    check(s == 200 and rk["total"] == STUDENTS + 1 and len(rk["ranking"]) == STUDENTS + 1,
          "排行榜包含全部 %d 份已判分答卷" % (STUDENTS + 1))
    s, stats = act("exam.stats", {}, teacher)
    check(s == 200 and stats["summary"]["gradedCount"] == STUDENTS + 1, "全站统计已判分数量一致")

    # 4. 重考限制并发：maxAttempts=1 时并发开考不绕过上限
    s, limit_exam = act("exam.create", {
        "title": "并发重考限制 " + RUN_ID, "questionIds": [q1["id"]],
        "durationMinutes": 10, "maxAttempts": 1, "publish": True}, teacher)
    limit_id = limit_exam["id"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        lstarts = list(pool.map(lambda _: act("exam.start", {"examId": limit_id}, alice), range(8)))
    lids = {r[1].get("attemptId") for r in lstarts if r[0] == 200}
    check(all(r[0] == 200 for r in lstarts) and len(lids) == 1,
          "限次试卷并发开考仍复用同一进行中答卷（不绕过次数上限）")
    limit_attempt = next(iter(lids))
    act("exam.submit", {"attemptId": limit_attempt, "answers": {str(q1["id"]): q1["answer"]}}, alice)
    s, again = act("exam.start", {"examId": limit_id}, alice)
    check(s == 400, "用完次数后再次开考被拒绝")

    print("CONCURRENCY_CHECK: %d/%d passed" % (COUNT - FAILED, COUNT))
    if FAILED:
        raise SystemExit(1)
    print("CONCURRENCY_CHECK_ALL_PASSED")


if __name__ == "__main__":
    main()
