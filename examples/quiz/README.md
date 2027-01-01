# 在线答题系统（HyperFlow 框架示例）

用「**模型声明 `models.json` + 纯业务动作 `QuizService` + 单文件 Web 界面**」构建的完整答题系统，零框架注解、零第三方依赖，作为「只写业务即可部署」的端到端测试。

## 功能

- **题库管理**：单选 / 多选 / 判断三类题型，分类、难度、分值、选项、正确答案、解析；新增、编辑、删除、批量 JSON 导入、一键载入 8 道示例题。
- **试卷管理**：手动勾选题目或按分类随机抽题组卷，自动汇总总分、设置及格线与考试时长；草稿 / 发布 / 关闭生命周期。
- **在线答题**：限时倒计时（前端到点自动交卷 + 服务端截止时间双重校验）、单选/多选/判断作答、刷新后恢复进行中答卷、重复开始不会重复生成答卷。
- **自动判分**：服务端统一判分（多选题答案排序归一化、判断题 T/F 归一化），提交后返回逐题对错、你的答案、正确答案与解析；已判分答卷重复提交幂等。
- **成绩与统计**：总览卡片（试卷数、答题次数、平均分、通过率、最高分）、各试卷表现、我的答题记录与详情回看、题目正确率排行。
- **治理能力（框架自动提供）**：`HYPERFLOW_API_TOKEN` 令牌认证、`/actions/*` 稳定管道（超时/舱壁/追踪/幂等/审计）、`/api/t_*` 自动 CRUD、`/openapi.json`、`/metrics`、`/health/live`、`/health/ready`、一对多关系 `GET /api/t_exam/{id}/attempts`、敏感字段 `answer` 在 CRUD 默认隐藏。

## 文件

| 文件 | 说明 |
|---|---|
| `models.json` | `Question` / `Exam` / `Attempt` 三个模型的声明式配置（字段、规则、关系、敏感字段） |
| `QuizApp.java` | 纯业务动作 `QuizService`（题库、组卷、答题、判分、统计）与启动装配 `main` |
| `index.html` | 单文件 Web 界面（题库 / 试卷 / 答题 / 统计四个页签） |
| `smoke-test.sh` + `smoke_check.py` | 端到端自动化冒烟（编译→启动→27 项业务与治理断言） |

## 运行

```bash
# 1) 构建可运行单 jar
mvn -B -DskipTests package
bash scripts/build-runnable-jar.sh

# 2) 编译业务类并启动（JDK 21）
javac --release 21 -cp dist/hyperflow-demo.jar -d examples/quiz/classes examples/quiz/QuizApp.java

# Windows 用分号分隔 classpath；Linux/macOS 用冒号
HYPERFLOW_API_TOKEN=quiz-demo-token HYPERFLOW_API_USER=alice HYPERFLOW_API_TENANT=t1 \
  java -Xmx192m -cp "dist/hyperflow-demo.jar;examples/quiz/classes" \
  QuizApp 8080 examples/quiz/models.json examples/quiz data/quiz
```

打开 <http://127.0.0.1:8080/quiz/>，在右上角填入令牌 `quiz-demo-token` 并保存；点击「载入示例题库」即可开始体验。

## 自动化验证

```bash
bash examples/quiz/smoke-test.sh
```

脚本会自动编译 `QuizApp`、在 `18090` 端口启动独立实例（临时数据写入 `target/quiz-smoke/`），并验证 27 项断言：未认证 401、题库校验、组卷、答题不泄漏答案、进行中答卷恢复、空答 0 分、满分通过、幂等提交、统计、CRUD 敏感字段隐藏、关系端点、关闭试卷后不可再答等。

## 业务动作一览（`POST /actions/{name}`）

| 动作 | 说明 |
|---|---|
| `quiz.seedDemo` | 空题库时载入 8 道示例题 |
| `question.create` / `question.update` / `question.delete` | 题目增改删（答案合法性、选项范围、多选至少 2 项等业务校验） |
| `question.import` / `question.list` / `question.stats` | 批量导入、题库查询（含答案，仅管理视图）、题目正确率统计 |
| `exam.create` / `exam.publish` / `exam.close` / `exam.delete` | 组卷、发布、关闭、删除（已有答题记录时拒绝删除） |
| `exam.start` | 开始/恢复答题，返回题目视图（不含答案与解析）与截止时间 |
| `exam.submit` / `exam.result` / `exam.myAttempts` | 交卷判分（幂等）、查看结果详情、我的答题记录 |
| `exam.stats` | 总览与各试卷统计 |

## 说明

- 示例使用 `StaticTokenVerifier` 单令牌身份（`alice/t1`），生产应接入 `UnifiedTokenVerifier`（HS256/RS256/JWKS）并按角色拆分管理端与考生端权限。
- 题目 `answer` 与答卷 `detail` 声明为 `sensitive`，自动 CRUD 默认不返回；答题视图由 `exam.start` 业务动作显式裁剪。
- 数据默认落盘 `data/quiz`（`FileRecordStore`），重启不丢失；也可替换为 `JdbcRecordStore` / 分片存储而不改业务代码。

## 框架能力接入（补齐 AF~AI 后）

本示例同时作为框架新能力的演示载体：

- **受治理规则校验**：题目写入前经 `BusinessGateway.validate("Question", record)` 复用 `models.json` 声明式 rules 兜底（业务自身的题型/选项/答案一致性校验无法声明式表达，仍由 `normalizeQuestion` 负责）。
- **持久化序列器**：三张表主键经 `Running.sequencer()`（`FileSequencer`，落盘于 `data/quiz/sequencer/`）发放，重启不回退；绑定时自动从存量数据恢复水位，序列号与既有记录不冲突。
- **CAS 乐观锁判分**：`exam.submit` 采用「读版本 → 确定性判分 → `casUpdate` 提交」，并发交卷冲突自动重读重判，杜绝相互覆盖。
- **批量原子写导入**：`question.import` 经 `store.batch` 一次提交全部题目（补齐 AK 事务语义），任一失败整体回滚，不再出现"导入了半截题库"；不支持批写的存储自动降级为逐条插入。
- **错误提示**：结构化错误体 `{"error":"BAD_REQUEST","detail":"…"}`，前端提示优先展示 `detail`。
- **查询语义边界**：题库是租户共享资源（学生要答他人出的题），组卷选题走 `RecordStorePort` 租户级读取；本人答卷列表（`exam.myAttempts`）等用户域数据才适合走调用者权限的网关查询。
