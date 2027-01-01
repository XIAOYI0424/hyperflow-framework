import json
import sys
import urllib.error
import urllib.request

PORT = sys.argv[1]
TOKEN = sys.argv[2]
BASE = f"http://127.0.0.1:{PORT}"


def call(method, path, body=None, auth=True, headers=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if auth:
        req.add_header("Authorization", "Bearer " + TOKEN)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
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


def action(name, body=None, auth=True):
    return call("POST", "/actions/" + name, body or {}, auth=auth)


def expect(cond, msg):
    if not cond:
        raise AssertionError(msg)
    print("  PASS:", msg)


# 1) 静态页面与探针
status, _ = call("GET", "/quiz/", auth=False)
expect(status == 200, "GET /quiz/ 返回 200")
status, body = call("GET", "/health/ready", auth=False)
expect(status == 200 and body.get("status") == "READY", "健康探针 READY")

# 2) 未认证访问被拒绝
status, _ = action("question.list", {}, auth=False)
expect(status == 401, "未认证调用业务动作返回 401")

# 3) 种子题库
status, body = action("quiz.seedDemo")
expect(status == 200 and body["seeded"] == 8, "载入 8 道示例题")
status, bank = action("question.list")
questions = bank["questions"]
expect(len(questions) == 8 and all("answer" in q for q in questions), "题库列表返回 8 题且含答案")

# 4) 校验规则：非法答案被拒
status, _ = action("question.create", {
    "type": "SINGLE", "category": "Java", "difficulty": "EASY", "stem": "非法答案测试",
    "options": ["A项", "B项"], "answer": "D", "score": 10})
expect(status == 400, "答案超出选项范围被 400 拒绝")

# 5) 新增一道多选题
status, created = action("question.create", {
    "type": "MULTIPLE", "category": "Java", "difficulty": "MEDIUM", "stem": "以下属于 Java 集合框架的有？",
    "options": ["ArrayList", "HashMap", "String", "HashSet"], "answer": "ABD", "score": 20, "analysis": "String 不是集合。"})
expect(status == 200 and created["answer"] == "ABD", "新增多选题成功")
multi_id = created["id"]

# 6) 创建试卷（选 5 道示例题 + 新多选题）
ids = [q["id"] for q in questions[:5]] + [multi_id]
status, exam = action("exam.create", {
    "title": "Java 综合测验", "description": "冒烟测试用试卷", "questionIds": ids,
    "durationMinutes": 30, "passScore": 30, "publish": True})
expect(status == 200 and exam["status"] == "PUBLISHED" and exam["question_count"] == 6,
       "创建并发布试卷（6 题）")
exam_id = exam["id"]
expect(exam["total_score"] == sum(q["score"] for q in questions[:5]) + 20, "试卷总分自动汇总")

# 7) 开始答题：不下发答案
status, start = action("exam.start", {"examId": exam_id})
expect(status == 200 and len(start["questions"]) == 6, "开始答题返回 6 道题")
expect(all("answer" not in q and "analysis" not in q for q in start["questions"]),
       "答题视图不泄漏正确答案与解析")
attempt1 = start["attemptId"]
expect(start["resumed"] is False and start["remainingSeconds"] > 0, "新答卷计时开始")

# 8) 重复开始同一试卷：恢复同一进行中答卷
status, resumed = action("exam.start", {"examId": exam_id})
expect(resumed["attemptId"] == attempt1 and resumed["resumed"] is True, "重复开始恢复进行中答卷")

# 9) 提交错误答案：0 分且不通过
status, result = action("exam.submit", {"attemptId": attempt1, "answers": {}})
expect(status == 200 and result["score"] == 0 and result["passed"] is False and result["correctCount"] == 0,
       "空答案判 0 分且不通过")
expect(len(result["detail"]) == 6 and all(not d["correct"] for d in result["detail"]), "判分明细覆盖全部题目")
status, replay = action("exam.submit", {"attemptId": attempt1, "answers": {}})
expect(replay["score"] == 0, "重复提交已判分答卷幂等返回原结果")

# 10) 提交正确答案：满分通过
status, start2 = action("exam.start", {"examId": exam_id})
attempt2 = start2["attemptId"]
expect(attempt2 != attempt1, "重新开始生成新答卷")
answer_by_id = {q["id"]: q["answer"] for q in questions}
answer_by_id[multi_id] = "ABD"
answers = {str(q["id"]): answer_by_id[q["id"]] for q in start2["questions"]}
status, full = action("exam.submit", {"attemptId": attempt2, "answers": answers})
expect(full["score"] == exam["total_score"] and full["passed"] is True and full["correctCount"] == 6,
       "全对得满分并通过")
expect(all(d["correct"] for d in full["detail"]), "满分答卷明细全部正确")

# 11) 查看结果 & 我的答卷
status, res = action("exam.result", {"attemptId": attempt2})
expect(status == 200 and res["score"] == full["score"], "查询已判分答卷详情")
status, mine = action("exam.myAttempts")
expect(len(mine["attempts"]) == 2, "我的答题记录包含 2 次作答")

# 12) 统计
status, stats = action("exam.stats")
summary = stats["summary"]
expect(summary["examCount"] == 1 and summary["gradedCount"] == 2, "统计：1 张试卷 2 份已判分")
expect(summary["passRate"] == 50.0, "统计：通过率 50%")
status, qstats = action("question.stats")
expect(len(qstats["questions"]) == 9, "题目统计覆盖全部 9 题")
answered_twice = [q for q in qstats["questions"] if q["answered"] == 2]
expect(len(answered_twice) == 6, "试卷内 6 题各作答 2 次，未入卷题目作答 0 次")
expect(all(q["accuracy"] == 50.0 for q in answered_twice), "每道入卷题正确率 50%（一次错一次对）")

# 13) 治理：CRUD 读取隐藏敏感答案；关系端点可用
status, crud_questions = call("GET", "/api/t_question")
expect(status == 200 and len(crud_questions) == 9, "自动 CRUD GET /api/t_question 可用")
expect(all("answer" not in q for q in crud_questions), "CRUD 默认隐藏敏感字段 answer")
status, relations = call("GET", f"/api/t_exam/{exam_id}/attempts")
expect(status == 200 and len(relations) == 2, "一对多关系端点返回该试卷 2 份答卷")

# 14) 关闭试卷后不可再开始
status, _ = action("exam.close", {"id": exam_id})
expect(status == 200, "关闭试卷成功")
status, _ = action("exam.start", {"examId": exam_id})
expect(status == 400, "已关闭试卷不可再开始答题")

print("ALL_CHECKS_PASSED")
