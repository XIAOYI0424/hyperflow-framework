# 在线答题系统（HyperFlow 框架示例）

用「**模型声明 `models.json` + 纯业务动作 `QuizService` + 单文件 Web 界面**」构建的完整答题系统，零框架注解、零第三方 compile 依赖，作为「只写业务即可部署」的端到端测试。

## 功能

- **动态身份与角色**：6 角色用户目录（`admin`/`teacher`/`assistant`/`alice`/`bob` + 第二租户 `t2admin`/`t2student`），PBKDF2WithHmacSHA256 口令登录 `/auth/login`；教职（`data:all`）管理题库/试卷/统计，学生仅答题与本人记录；`assistant` 无 `columns:all` 看不到敏感答案（列级权限分层）。
- **题库管理**：单选 / 多选 / 判断三类题型，分类、难度、分值、选项、正确答案、解析；新增、编辑、删除、批量 JSON 导入（原子写）、一键载入 8 道示例题。
- **试卷管理**：手动勾选题目或按分类随机抽题组卷，自动汇总总分、设置及格线、考试时长、**最大答题次数（0 不限）**；草稿 / 发布 / 关闭生命周期；`exam.list` 学生仅见已发布且不含题目 ID。
- **在线答题**：限时倒计时（前端到点自动交卷 + 服务端截止时间双重校验）、单选/多选/判断作答、**草稿自动保存与恢复**（`exam.saveDraft`，CAS 防覆盖）、刷新后恢复进行中答卷、重复开始不会重复生成答卷（并发互斥锁防重复建卷）。
- **自动判分**：服务端统一判分（多选题答案排序归一化、判断题 T/F 归一化、部分答对按题给分），提交后返回逐题对错、你的答案、正确答案与解析；已判分答卷重复提交幂等。
- **成绩与统计**：总览卡片（试卷数、答题次数、平均分、通过率、最高分）、各试卷表现、**我的答题记录状态筛选与分页**、**成绩排行榜**（分数降序、用时升序 Top N）、**错题本**（聚合本人错题：错误次数、正确答案、解析）、题目正确率排行。
- **治理能力（框架自动提供）**：PBKDF2 登录 / 登录失败限流 429 / 登录审计 / 用户管控 `/auth/users`、`/actions/*` 稳定管道（超时/舱壁/追踪/幂等 X-Request-Id/审计）、`/api/t_*` 自动 CRUD、`/openapi.json`、`/metrics`（含存储监控段）、`/health/live`、`/health/ready`、一对多关系 `GET /api/t_exam/{id}/attempts`、敏感字段 `answer`/`detail` 按列级权限隐藏。

## 文件

| 文件 | 说明 |
|---|---|
| `models.json` | `Question` / `Exam` / `Attempt` 三个模型的声明式配置（字段、规则、关系、敏感字段，`Exam.max_attempts`） |
| `users.json` | 演示动态身份目录：admin/teacher/assistant/alice/bob（t1）+ t2admin/t2student（t2），PBKDF2 口令哈希与角色权限（`data:all,columns:all` / `data:all` / `data:self`） |
| `QuizApp.java` | 纯业务动作 `QuizService`（题库、组卷、答题、草稿、判分、错题本、排行、统计）与启动装配 `main`；存储经 `InstrumentedRecordStore` 接入监控 |
| `index.html` | 单文件 Web UI：用户名/口令登录、按角色显示页签（题库 / 试卷 / 在线答题 / 成绩与统计 + 排行榜 + 错题本） |
| `smoke-test.sh` | 一键端到端验收：依次在干净实例上运行 5 组套件 |
| `smoke_check.py` | 业务闭环冒烟（81 项断言：身份/角色/多租户/组卷/答题/判分/草稿/错题本/排行/分页） |
| `framework_check.py` | 框架能力全景验收（56 项断言，9 大能力组，支持 `--json`） |
| `concurrency_check.py` | 并发一致性（并发开考互斥/并发交卷一致/多学生并发/限次并发不绕过，9 项） |
| `production_check.py` | 生产运维验收（登录限流 429 + 审计、用户管控生命周期、`/metrics` 存储段，25 项）+ 重启持久化两段式（7 项） |

## 运行

```bash
# 1) 构建可运行单 jar
mvn -B -DskipTests package
bash scripts/build-runnable-jar.sh

# 2) 编译业务类并启动（JDK 21）
javac --release 21 -cp dist/hyperflow-demo.jar -d examples/quiz/classes examples/quiz/QuizApp.java

# Windows 用分号分隔 classpath；Linux/macOS 用冒号
java -Xmx192m -cp "dist/hyperflow-demo.jar;examples/quiz/classes" \
  QuizApp 8080 examples/quiz/models.json examples/quiz data/quiz examples/quiz/users.json
```

打开 <http://127.0.0.1:8080/quiz/>，使用下表演示账号登录（口令仅用于本地演示）：

| 用户 | 口令 | 角色 | 租户 | 权限 |
|---|---|---|---|---|
| `teacher` | `teacher-pass-2027` | teacher | t1 | `data:all`、`columns:all`（出题/组卷/统计） |
| `admin` | `admin-pass-2027` | admin | t1 | `data:all`、`columns:all`（含用户管控） |
| `assistant` | `proctor-pass-2027` | assistant | t1 | `data:all`（无 `columns:all`，看不到答案） |
| `alice` | `alice-pass-2027` | student | t1 | `data:self`（仅本人答卷/错题本） |
| `bob` | `bob-pass-2027` | student | t1 | `data:self` |
| `t2admin` | `t2admin-pass-2027` | admin | t2 | `data:all`、`columns:all`（第二租户） |
| `t2student` | `t2student-pass-2027` | student | t2 | `data:self`（第二租户学生） |

> 若不传第 5 个参数且未放置 `users.json`，回退环境变量 `HYPERFLOW_API_TOKEN` 单令牌基线（无角色权限，仅建议测试用）。

## 自动化验证

```bash
mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh
bash examples/quiz/smoke-test.sh
# 一键依次运行 5 组验收，输出 QUIZ_ALL_SUITES_OK
```

五组验收（每组独立数据目录 + 独立用户文件副本，互不污染）：

1. **业务闭环 `smoke_check.py`（81 项）**：PBKDF2 登录与角色门禁（学生不可出题/读题库/看统计）、双租户隔离、种子题库、规则校验、组卷发布/草稿不可见、答题不泄漏答案、恢复进行中答卷、跨学生越权拒绝、判分与幂等提交、统计、列级敏感答案脱敏（助手无答案/教师可见）、CRUD 隐藏敏感字段、关系端点、关闭试卷、**草稿保存与恢复、重考次数限制、错题本、排行榜、答卷状态筛选与分页**。
2. **框架全景 `framework_check.py`（56 项，9 组）**：认证与动态身份、身份来源铁律（H1 伪造头无效）、声明式元数据/规则/列级脱敏、批量原子写、受治理查询与关系端点、CAS 与归属隔离、可观测性（`/metrics` 存储段、`/openapi.json`）、静态站点/路径穿越/稳定性管道头、`X-Request-Id` 幂等重放。
3. **并发一致性 `concurrency_check.py`（9 项）**：同一学生并发 8 次开考只生成 1 份答卷、并发 8 次交卷得分一致（CAS 防覆盖）、12 名学生并发作答全部满分、`maxAttempts=1` 并发不绕过上限。
4. **生产运维 `production_check.py`（25 项）**：登录失败限流 429 + 审计不含口令、用户管控（创建/改密令牌不变/删除后令牌立即失效/学生 403）、`/metrics` 存储监控段、`X-Request-Id` 重复交卷幂等。
5. **重启持久化（`restart_setup` → 停止 → 同目录重启 → `restart_verify`，7 项）**：题目/试卷/答卷/动态用户跨重启持久化，序列器不回退（新题/新卷/新答卷 ID 递增）。

## 业务动作一览（`POST /actions/{name}`，需 Bearer 令牌）

| 动作 | 权限 | 说明 |
|---|---|---|
| `quiz.seedDemo` | 教职 | 空题库时载入 8 道示例题 |
| `question.create` / `question.update` / `question.delete` | 教职 | 题目增改删（答案合法性、选项范围、多选至少 2 项等业务校验） |
| `question.import` / `question.list` / `question.stats` | 教职 | 批量导入（原子写）、题库查询（答案按 `columns:all` 可见）、题目正确率统计 |
| `exam.create` / `exam.publish` / `exam.close` / `exam.delete` | 教职 | 组卷（支持 `maxAttempts`）、发布、关闭、删除（已有答题记录时拒绝删除） |
| `exam.list` | 所有登录用户 | 学生仅见已发布且不含题目ID；教职可见全部状态与题目ID |
| `exam.start` | 登录用户 | 开始/恢复答题（不含答案与解析）、恢复草稿、校验截止时间与最大次数；同学生同卷并发互斥 |
| `exam.saveDraft` | 本人 | 草稿自动保存（仅进行中答卷；超时置 EXPIRED 并拒绝） |
| `exam.submit` / `exam.result` / `exam.myAttempts` | 本人（教职可查看） | 交卷判分（幂等）、结果详情、答卷记录（`status` 筛选 + `pageNo/pageSize` 分页） |
| `exam.wrongBook` | 登录用户 | 本人错题本（错误次数、最近错误时间、正确答案与解析） |
| `exam.ranking` | 登录用户 | 按试卷成绩排行（分数降序、用时升序，`limit` 可调） |
| `exam.stats` | 教职 | 总览与各试卷统计 |

## 说明

- 题目 `answer` 与答卷 `detail` 声明为 `sensitive`：自动 CRUD 默认不返回（无 `columns:all`）；业务动作 `question.list` 同样按 `columns:all` 裁剪；`exam.start` 永远不下发答案与解析。
- 题库/试卷是租户共享资源，组卷选题走 `RecordStorePort` 租户级读取；本人答卷/错题本/分页走 `BusinessGateway` 受治理查询（权限过滤先行）。
- 数据默认落盘 `data/quiz`（`FileRecordStore` + `FileSequencer`），重启不丢、序列不回退；存储经 `InstrumentedRecordStore` 包装，业务与管理端共享 `/metrics` 存储监控段。

## 框架能力接入

- **受治理规则校验**：题目写入前经 `BusinessGateway.validate("Question", record)` 复用 `models.json` 声明式 rules 兜底（题型/选项/答案一致性由 `normalizeQuestion` 负责）。
- **持久化序列器**：三张表主键经 `Running.sequencer()`（`FileSequencer`，落盘于 `data/quiz/sequencer/`）发放，重启不回退；绑定时从存量数据恢复水位。
- **CAS 乐观锁**：`exam.submit` 采用「读版本 → 确定性判分 → `casUpdate` 提交」，并发交卷冲突自动重读重判；`exam.saveDraft` 同样 CAS 更新；开考用每（租户+用户+试卷）互斥锁防并发重复建卷。
- **批量原子写导入**：`question.import` 经 `store.batch` 一次提交全部题目，任一失败整体回滚；不支持批写的存储自动降级为逐条插入。
- **幂等与错误结构**：`/actions/*` 默认管道含 `IdempotencyStage`（`X-Request-Id` 防重）、超时、租户舱壁、追踪、审计；结构化错误体 `{"error":"BAD_REQUEST","detail":"…"}`。
- **查询语义边界**：题库是租户共享资源（学生要答他人出的题），组卷选题走 `RecordStorePort` 租户级读取；本人答卷列表与分页等用户域数据走调用者权限的网关查询。
