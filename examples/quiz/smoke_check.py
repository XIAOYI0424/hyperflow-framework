#!/usr/bin/env python3
"""在线答题系统端到端冒烟：PBKDF2 动态身份（教师/学生/管理员）、多租户、角色权限、
题库、组卷、限时答题、判分、幂等、统计与 CRUD 治理断言。"""
import json
import sys
import urllib.error
import urllib.request

PORT = sys.argv[1] if len(sys.argv) > 1 else "18090"
HOST = sys.argv[2] if len(sys.argv) > 2 else "127.0.0.1"
BASE = "http://" + HOST + ":" + PORT
COUNT = 0
FAILED = 0


def call(method, path, body=None, token=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            raw = resp.read().decode("utf-8")
            try:
                return resp.status, (json.loads(raw) if raw else None)
            except json.JSONDecodeError:
                return resp.status, raw
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            parsed = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            parsed = raw
        return e.code, parsed


def action(name, body=None, token=None):
    return call("POST", "/actions/" + name, body or {}, token)


def login(username, password):
    return call("POST", "/auth/login", {"username": username, "password": password})


def expect(cond, msg):
    global COUNT, FAILED
    COUNT += 1
    if not cond:
        FAILED += 1
        print("  FAIL:", msg)
    else:
        print("  PASS:", msg)


def main():
    # 1) 静态页面与探针
    status, _ = call("GET", "/quiz/")
    expect(status == 200, "GET /quiz/ 返回 200")
    status, body = call("GET", "/health/ready")
    expect(status == 200 and body.get("status") == "READY", "健康探针 READY")

    # 2) 未认证访问被拒绝
    status, _ = action("question.list", {})
    expect(status == 401, "未认证调用业务动作返回 401")

    # 3) 动态身份（PBKDF2 登录）与角色
    status, _ = login("teacher", "wrong-pass")
    expect(status == 401, "错误口令登录 401（fail-closed）")
    s, tl = login("teacher", "teacher-pass-2027")
    expect(s == 200 and "teacher" in tl.get("roles", []), "教师 PBKDF2 登录成功")
    teacher = tl["token"]
    s, al = login("alice", "alice-pass-2027")
    expect(s == 200 and "student" in al.get("roles", []), "学生 alice PBKDF2 登录成功")
    alice = al["token"]
    s, bl = login("bob", "bob-pass-2027")
    expect(s == 200, "学生 bob PBKDF2 登录成功")
    bob = bl["token"]
    s, pl = login("admin", "admin-pass-2027")
    expect(s == 200 and "admin" in pl.get("roles", []), "管理员 PBKDF2 登录成功")
    admin = pl["token"]
    check_users, users = call("GET", "/auth/users", token=admin)
    expect(check_users == 200 and len(users.get("users", [])) == 7, "管理员读取用户目录 7 人（双租户+教师+学生+助教）")
    expect(all("passwordHash" not in u and "token" not in u for u in users["users"]),
           "用户摘要不回显口令哈希与令牌")

    # 4) 角色门禁：学生不可管理题库/试卷/统计
    status, _ = action("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "学生越权出题",
        "options": ["A项", "B项"], "answer": "A", "score": 5}, alice)
    expect(status == 400, "学生无法新增题目（仅教职可管理）")
    status, _ = action("question.list", {}, alice)
    expect(status == 400, "学生不可读取带答案的题库列表（防泄题）")
    status, _ = action("exam.stats", {}, alice)
    expect(status == 400, "学生不可查看全站统计")
    status, _ = action("question.stats", {}, alice)
    expect(status == 400, "学生不可查看题目正确率分析")
    status, _ = action("quiz.seedDemo", {}, alice)
    expect(status == 400, "学生不可载入示例题库")

    # 5) 教师载入示例题库
    status, body = action("quiz.seedDemo", {}, teacher)
    expect(status == 200 and body["seeded"] == 8, "教师载入 8 道示例题")
    status, bank = action("question.list", {}, teacher)
    questions = bank["questions"]
    expect(len(questions) == 8 and all("answer" in q for q in questions), "教师题库列表返回 8 题且含答案")

    # 6) 校验规则：非法答案被拒
    status, _ = action("question.create", {
        "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "非法答案测试",
        "options": ["A项", "B项"], "answer": "D", "score": 10}, teacher)
    expect(status == 400, "答案超出选项范围被 400 拒绝")

    # 7) 教师新增多选题
    status, created = action("question.create", {
        "type": "MULTIPLE", "category": "Java", "difficulty": "MEDIUM", "stem": "以下属于 Java 集合框架的有？",
        "options": ["ArrayList", "HashMap", "String", "HashSet"], "answer": "ABD", "score": 20,
        "analysis": "String 不是集合。"}, teacher)
    expect(status == 200 and created["answer"] == "ABD", "教师新增多选题成功")
    multi_id = created["id"]

    # 8) 教师创建试卷（选 5 道示例题 + 新多选题）
    ids = [q["id"] for q in questions[:5]] + [multi_id]
    status, exam = action("exam.create", {
        "title": "Java 综合测验", "description": "冒烟测试用试卷", "questionIds": ids,
        "durationMinutes": 30, "passScore": 30, "publish": True}, teacher)
    expect(status == 200 and exam["status"] == "PUBLISHED" and exam["question_count"] == 6,
           "创建并发布试卷（6 题）")
    exam_id = exam["id"]
    expect(exam["total_score"] == sum(q["score"] for q in questions[:5]) + 20, "试卷总分自动汇总")

    # 8.1) 草稿试卷对学生不可见；已发布对全体可见且不含题目ID
    status, draft = action("exam.create", {
        "title": "未发布草稿试卷", "questionIds": ids[:2], "durationMinutes": 10, "publish": False}, teacher)
    expect(status == 200 and draft["status"] == "DRAFT", "创建草稿试卷")
    s, exam_list_student = action("exam.list", {}, alice)
    expect(s == 200 and exam_list_student["total"] == 1
           and exam_list_student["exams"][0]["id"] == exam_id, "学生 exam.list 仅见已发布试卷")
    expect("questionIds" not in exam_list_student["exams"][0], "学生 exam.list 不含题目ID")
    s, exam_list_teacher = action("exam.list", {}, teacher)
    expect(s == 200 and exam_list_teacher["total"] == 2, "教师 exam.list 可见全部 2 张试卷（含草稿）")

    # 9) 开始答题：不下发答案
    status, start = action("exam.start", {"examId": exam_id}, alice)
    expect(status == 200 and len(start["questions"]) == 6, "开始答题返回 6 道题")
    expect(all("answer" not in q and "analysis" not in q for q in start["questions"]),
           "答题视图不泄漏正确答案与解析")
    attempt1 = start["attemptId"]
    expect(start["resumed"] is False and start["remainingSeconds"] > 0, "新答卷计时开始")

    # 10) 重复开始同一试卷：恢复同一进行中答卷；bob 之间独立
    status, resumed = action("exam.start", {"examId": exam_id}, alice)
    expect(resumed["attemptId"] == attempt1 and resumed["resumed"] is True, "重复开始恢复进行中答卷")
    s, bob_start = action("exam.start", {"examId": exam_id}, bob)
    expect(s == 200 and bob_start["attemptId"] != attempt1, "不同学生答卷相互独立")
    s, _ = action("exam.submit", {"attemptId": attempt1, "answers": {}}, bob)
    expect(s == 400, "bob 无权提交 alice 的答卷")

    # 11) 提交错误答案：0 分且不通过；重复提交幂等
    status, result = action("exam.submit", {"attemptId": attempt1, "answers": {}}, alice)
    expect(status == 200 and result["score"] == 0 and result["passed"] is False and result["correctCount"] == 0,
           "空答案判 0 分且不通过")
    expect(len(result["detail"]) == 6 and all(not d["correct"] for d in result["detail"]), "判分明细覆盖全部题目")
    status, replay = action("exam.submit", {"attemptId": attempt1, "answers": {}}, alice)
    expect(replay["score"] == 0, "重复提交已判分答卷幂等返回原结果")
    s, _ = action("exam.result", {"attemptId": attempt1}, bob)
    expect(s == 400, "bob 无权查看 alice 的答卷结果")

    # 12) 提交正确答案：满分通过
    status, start2 = action("exam.start", {"examId": exam_id}, alice)
    attempt2 = start2["attemptId"]
    expect(attempt2 != attempt1, "重新开始生成新答卷")
    answer_by_id = {q["id"]: q["answer"] for q in questions}
    answer_by_id[multi_id] = "ABD"
    answers = {str(q["id"]): answer_by_id[q["id"]] for q in start2["questions"]}
    status, full = action("exam.submit", {"attemptId": attempt2, "answers": answers}, alice)
    expect(full["score"] == exam["total_score"] and full["passed"] is True and full["correctCount"] == 6,
           "全对得满分并通过")
    expect(all(d["correct"] for d in full["detail"]), "满分答卷明细全部正确")

    # 13) 查看结果 & 我的答卷
    status, res = action("exam.result", {"attemptId": attempt2}, alice)
    expect(status == 200 and res["score"] == full["score"], "查询已判分答卷详情")
    status, mine = action("exam.myAttempts", {}, alice)
    expect(len(mine["attempts"]) == 2, "我的答题记录包含 2 次作答")

    # 14) 统计（教职）
    status, stats = action("exam.stats", {}, teacher)
    summary = stats["summary"]
    expect(status == 200 and summary["examCount"] == 2 and summary["gradedCount"] == 2,
           "统计：2 张试卷（含草稿）2 份已判分")
    expect(summary["passRate"] == 50.0, "统计：通过率 50%")
    status, qstats = action("question.stats", {}, teacher)
    expect(len(qstats["questions"]) == 9, "题目统计覆盖全部 9 题")
    answered_twice = [q for q in qstats["questions"] if q["answered"] == 2]
    expect(len(answered_twice) == 6, "试卷内 6 题各作答 2 次，未入卷题目作答 0 次")
    expect(all(q["accuracy"] == 50.0 for q in answered_twice), "每道入卷题正确率 50%（一次错一次对）")

    # 15) 治理：列级敏感字段（助教 data:all 无 columns:all 看不到答案）；自动 CRUD 与关系端点
    s, asl = login("assistant", "proctor-pass-2027")
    expect(s == 200 and "assistant" in asl.get("roles", []), "助教 PBKDF2 登录成功")
    assistant = asl["token"]
    s, abank = action("question.list", {}, assistant)
    expect(s == 200 and abank["total"] == 9 and all("answer" not in q for q in abank["questions"]),
           "助教无 columns:all 看不到题库敏感答案（列级权限分层）")
    s, tbank = action("question.list", {}, teacher)
    expect(all("answer" in q for q in tbank["questions"]), "教师具备 columns:all 可见题库答案")
    status, crud_questions = call("GET", "/api/t_question", token=assistant)
    expect(status == 200 and len(crud_questions) == 9, "自动 CRUD GET /api/t_question 可用")
    expect(all("answer" not in q for q in crud_questions), "CRUD 默认隐藏敏感字段 answer（无 columns:all）")
    status, relations = call("GET", "/api/t_exam/%d/attempts" % exam_id, token=teacher)
    expect(status == 200 and len(relations) == 3, "一对多关系端点返回该试卷 3 份答卷（alice 2 + bob 进行中 1）")

    # 16) 关闭试卷后不可再开始
    status, _ = action("exam.close", {"id": exam_id}, teacher)
    expect(status == 200, "关闭试卷成功")
    status, _ = action("exam.start", {"examId": exam_id}, alice)
    expect(status == 400, "已关闭试卷不可再开始答题")
    s, _ = action("exam.close", {"id": exam_id}, alice)
    expect(s == 400, "学生不可关闭试卷")

    # 17) 多租户隔离：t2 独立题库/试卷与答卷，跨租户拒绝
    s, t2 = login("t2admin", "t2admin-pass-2027")
    expect(s == 200 and t2.get("tenantId") == "t2", "第二租户 t2 管理员登录成功")
    t2admin = t2["token"]
    s, t2seed = action("quiz.seedDemo", {}, t2admin)
    expect(s == 200 and t2seed["seeded"] == 8, "t2 租户独立种子 8 题")
    s, t2bank = action("question.list", {}, t2admin)
    expect(s == 200 and t2bank["total"] == 8, "t2 题库仅本租户 8 题")
    s, t2_exam = action("exam.create", {
        "title": "t2 租户试卷", "questionIds": [t2bank["questions"][0]["id"]],
        "durationMinutes": 10, "publish": True}, t2admin)
    expect(s == 200 and t2_exam["status"] == "PUBLISHED", "t2 创建并发布试卷")
    s, t2student = login("t2student", "t2student-pass-2027")
    t2s = t2student["token"]
    s, t2_list = action("exam.list", {}, t2s)
    expect(s == 200 and t2_list["total"] == 1 and t2_list["exams"][0]["id"] == t2_exam["id"],
           "t2 学生可见本租户已发布试卷")
    s, _ = action("exam.start", {"examId": exam_id}, t2s)
    expect(s == 400, "t2 学生无法开始 t1 租户试卷（租户隔离）")
    s, _ = action("exam.start", {"examId": t2_exam["id"]}, alice)
    expect(s == 400, "t1 学生无法开始 t2 租户试卷（租户隔离）")
    s, t2_start = action("exam.start", {"examId": t2_exam["id"]}, t2s)
    expect(s == 200 and len(t2_start["questions"]) == 1, "t2 学生本地租户开始答题成功")

    # 18) 功能补全：草稿保存/恢复、重考次数限制、错题本、排行榜、我的答卷筛选分页
    q0, q1 = questions[5], questions[6]
    s, exam_d = action("exam.create", {
        "title": "草稿与重考限制测试", "questionIds": [q0["id"], q1["id"]],
        "durationMinutes": 15, "maxAttempts": 1, "publish": True}, teacher)
    expect(s == 200 and exam_d.get("max_attempts") == 1, "创建带最大答题次数限制(1)的试卷")
    exam_d_id = exam_d["id"]
    s, start_d = action("exam.start", {"examId": exam_d_id}, alice)
    expect(s == 200 and start_d["draftAnswers"] == {}, "新答卷草稿为空")
    attempt_d = start_d["attemptId"]
    s, saved = action("exam.saveDraft", {
        "attemptId": attempt_d, "answers": {str(q0["id"]): q0["answer"]}}, alice)
    expect(s == 200 and saved["saved"] == 1, "答题草稿自动保存成功")
    s, resumed_d = action("exam.start", {"examId": exam_d_id}, alice)
    expect(s == 200 and resumed_d["resumed"] is True
           and resumed_d["draftAnswers"].get(str(q0["id"])) == q0["answer"],
           "重新进入恢复已保存的草稿答案")
    s, _ = action("exam.saveDraft", {"attemptId": attempt_d, "answers": {}}, bob)
    expect(s == 400, "bob 无权保存 alice 答卷的草稿")
    s, full_d = action("exam.submit", {
        "attemptId": attempt_d,
        "answers": {str(q0["id"]): q0["answer"], str(q1["id"]): q1["answer"]}}, alice)
    expect(s == 200 and full_d["passed"] is True, "草稿恢复后提交满分通过")
    s, _ = action("exam.saveDraft", {"attemptId": attempt_d, "answers": {}}, alice)
    expect(s == 400, "已判分答卷不可再保存草稿")
    s, _ = action("exam.start", {"examId": exam_d_id}, alice)
    expect(s == 400, "达到最大答题次数后拒绝再次开始")
    s, bob_again = action("exam.start", {"examId": exam_d_id}, bob)
    expect(s == 200, "未达次数上限的其他学生仍可开始答题")

    s, wb = action("exam.wrongBook", {}, alice)
    expect(s == 200 and wb["total"] >= 6
           and all("correctAnswer" in q and "analysis" in q and q["wrongCount"] >= 1 for q in wb["questions"]),
           "错题本聚合本人做错题目（含正确答案/解析/错误次数）")
    wb_qids = {q["questionId"] for q in wb["questions"]}
    expect(all(qid in wb_qids for qid in ids), "空答 0 分答卷的 6 道错题全部进入错题本")
    s, wb_bob = action("exam.wrongBook", {}, bob)
    expect(s == 200 and wb_bob["total"] == 0, "bob 错题本为空（本人隔离）")
    s, rk = action("exam.ranking", {"examId": exam_id}, alice)
    expect(s == 200 and rk["total"] == 2 and len(rk["ranking"]) == 2
           and rk["ranking"][0]["score"] == exam["total_score"] and rk["ranking"][1]["score"] == 0,
           "成绩排行榜按分数降序（含 2 份已判分答卷）")
    expect(rk["ranking"][0]["rank"] == 1 and rk["ranking"][0]["userId"] == "alice", "排行榜名次与用户正确")
    s, rk2 = action("exam.ranking", {"examId": exam_id, "limit": 1}, alice)
    expect(s == 200 and len(rk2["ranking"]) == 1, "排行榜 limit 参数生效")
    s, all_attempts = action("exam.myAttempts", {}, alice)
    expect(s == 200 and all_attempts["total"] == 3, "alice 全部答卷 3 份")
    s, graded_only = action("exam.myAttempts", {"status": "GRADED"}, alice)
    expect(s == 200 and graded_only["total"] == 3, "我的答卷按状态筛选（GRADED）")
    s, none_in_progress = action("exam.myAttempts", {"status": "IN_PROGRESS"}, alice)
    expect(s == 200 and none_in_progress["total"] == 0, "我的答卷按状态筛选（IN_PROGRESS 为空）")
    s, pg1 = action("exam.myAttempts", {"pageNo": 1, "pageSize": 2}, alice)
    s2, pg2 = action("exam.myAttempts", {"pageNo": 2, "pageSize": 2}, alice)
    expect(s == 200 and s2 == 200 and len(pg1["attempts"]) == 2 and pg1["total"] == 3
           and len(pg2["attempts"]) == 1 and pg2["attempts"][0]["attemptId"] != pg1["attempts"][0]["attemptId"],
           "我的答卷分页正确（total 为全量 3）")

    print()
    print("TOTAL: %d/%d passed, %d failed" % (COUNT - FAILED, COUNT, FAILED))
    if FAILED:
        raise SystemExit(1)
    print("ALL_CHECKS_PASSED")


if __name__ == "__main__":
    main()
