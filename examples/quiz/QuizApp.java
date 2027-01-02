import io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory;
import io.github.xiaoyi0424.hyperflow.adapters.business.BusinessGateway;
import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.data.SequencerPort;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 在线答题系统示例：仅「模型声明 models.json + 纯业务动作 QuizService」，零框架注解、零基础设施依赖。
 *
 * <p>运行（仓库根目录，先执行 bash scripts/build-runnable-jar.sh 生成 dist/hyperflow-demo.jar）：
 * <pre>
 *   javac --release 21 -cp dist/hyperflow-demo.jar -d examples/quiz/classes examples/quiz/QuizApp.java
 *   java -cp dist/hyperflow-demo.jar:examples/quiz/classes QuizApp 8080 examples/quiz/models.json examples/quiz data/quiz
 * </pre>
 */
public final class QuizApp {

    private QuizApp() {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path modelFile = args.length > 1 ? Path.of(args[1]) : defaultPath("models.json", "examples/quiz/models.json");
        Path uiDir = args.length > 2 ? Path.of(args[2]) : defaultPath("index.html", "examples/quiz");
        Path dataDir = args.length > 3 ? Path.of(args[3]) : Path.of("data/quiz");
        Path usersFile = args.length > 4 ? Path.of(args[4]) : defaultPath("users.json", "examples/quiz/users.json");

        FileUserDirectory users = Files.isRegularFile(usersFile) ? FileUserDirectory.load(usersFile) : null;
        RecordStorePort store = new io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore(
                new FileRecordStore(dataDir));
        QuizService quiz = new QuizService(store);

        HyperFlowApplication.Builder builder = HyperFlowApplication.builder()
                .withModelConfig(modelFile)
                .withStore(store);
        if (users != null) {
            builder.withTokenVerifier(users);
        }
        HyperFlowApplication.Running app = builder
                .withAction("quiz.seedDemo", quiz::seedDemo)
                .withAction("question.create", quiz::createQuestion)
                .withAction("question.update", quiz::updateQuestion)
                .withAction("question.delete", quiz::deleteQuestion)
                .withAction("question.import", quiz::importQuestions)
                .withAction("question.list", quiz::listQuestions)
                .withAction("question.stats", quiz::questionStats)
                .withAction("exam.create", quiz::createExam)
                .withAction("exam.publish", quiz::publishExam)
                .withAction("exam.close", quiz::closeExam)
                .withAction("exam.delete", quiz::deleteExam)
                .withAction("exam.start", quiz::startExam)
                .withAction("exam.submit", quiz::submitExam)
                .withAction("exam.result", quiz::examResult)
                .withAction("exam.myAttempts", quiz::myAttempts)
                .withAction("exam.stats", quiz::examStats)
                .withAction("exam.list", quiz::listExams)
                .withAction("exam.saveDraft", quiz::saveDraft)
                .withAction("exam.wrongBook", quiz::wrongBook)
                .withAction("exam.ranking", quiz::ranking)
                .withStaticSite("/quiz/", uiDir)
                .start(port);

        // 接入宿主能力：受治理业务网关（条件查询/规则校验）与持久化序列器
        quiz.bind(app.gateway(), app.sequencer());

        System.out.println("HyperFlow Quiz listening: http://127.0.0.1:" + app.port() + "/quiz/");
        System.out.println("  Models:  " + modelFile.toAbsolutePath());
        System.out.println("  Data:    " + dataDir.toAbsolutePath());
        System.out.println("  Users:   " + (users == null ? "(未配置用户目录，使用环境变量令牌基线)" : usersFile.toAbsolutePath()));
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        Thread.currentThread().join();
    }

    private static Path defaultPath(String localName, String repoRelative) {
        Path local = Path.of(localName);
        return Files.isRegularFile(local) ? local : Path.of(repoRelative);
    }

    /** 纯业务服务：只依赖 Domain / SPI，可直接 new 出来单元测试。 */
    public static final class QuizService {
        static final String Q = "t_question";
        static final String E = "t_exam";
        static final String A = "t_attempt";
        static final long GRACE_MS = 5_000L;

        private final RecordStorePort store;
        private final java.util.concurrent.ConcurrentHashMap<String, Object> startLocks =
                new java.util.concurrent.ConcurrentHashMap<>();
        private final AtomicLong questionSeq;
        private final AtomicLong examSeq;
        private final AtomicLong attemptSeq;
        private volatile BusinessGateway gateway;
        private volatile SequencerPort sequencer;

        public QuizService(RecordStorePort store) {
            this.store = Objects.requireNonNull(store, "store");
            this.questionSeq = new AtomicLong(maxId(store, Q));
            this.examSeq = new AtomicLong(maxId(store, E));
            this.attemptSeq = new AtomicLong(maxId(store, A));
        }

        /**
         * 绑定宿主能力（启动后调用）：BusinessGateway 提供受治理条件查询与声明式规则校验，
         * SequencerPort 提供持久化主键序列。未绑定时退化为本地 AtomicLong（便于单元测试）。
         */
        public void bind(BusinessGateway gateway, SequencerPort sequencer) {
            this.gateway = gateway;
            this.sequencer = sequencer;
            // 序列器从存量数据恢复水位，避免重启后与既有主键冲突
            advanceSequence(sequencer, "quiz.question", maxId(store, Q));
            advanceSequence(sequencer, "quiz.exam", maxId(store, E));
            advanceSequence(sequencer, "quiz.attempt", maxId(store, A));
        }

        private static void advanceSequence(SequencerPort sequencer, String name, long maxExistingId) {
            while (sequencer.current(name) < maxExistingId) {
                sequencer.next(name);
            }
        }

        private long nextId(String sequenceName) {
            SequencerPort seq = sequencer;
            if (seq != null) {
                return seq.next(sequenceName);
            }
            return switch (sequenceName) {
                case "quiz.question" -> questionSeq.incrementAndGet();
                case "quiz.exam" -> examSeq.incrementAndGet();
                case "quiz.attempt" -> attemptSeq.incrementAndGet();
                default -> throw new IllegalArgumentException("Unknown sequence: " + sequenceName);
            };
        }

        // ---------------------------------------------------------------- 题库

        public Map<String, Object> seedDemo(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            if (!listTenant(Q, ctx).isEmpty()) {
                return Map.of("seeded", 0, "message", "题库已存在数据，跳过示例种子");
            }
            List<Map<String, Object>> seeds = List.of(
                    q("Java", "MEDIUM", "SINGLE", "以下哪个关键字用于实现接口？",
                            List.of("extends", "implements", "abstract", "interface"), "B",
                            "Java 中类实现接口使用 implements，接口继承接口使用 extends。", 10),
                    q("Java", "EASY", "JUDGE", "Java 中 String 是不可变对象。",
                            List.of(), "T", "String 内部字符数组不可变，修改会生成新对象。", 5),
                    q("Java", "HARD", "MULTIPLE", "关于 HashMap 的说法，正确的有？",
                            List.of("允许 null 键", "线程安全", "遍历顺序不保证", "默认初始容量 16"), "ACD",
                            "HashMap 非线程安全；允许一个 null 键；顺序不保证；默认容量 16。", 15),
                    q("数据库", "MEDIUM", "SINGLE", "事务 ACID 中的 I 指的是？",
                            List.of("原子性", "一致性", "隔离性", "持久性"), "C",
                            "Isolation 隔离性，指并发事务之间互不干扰。", 10),
                    q("数据库", "HARD", "MULTIPLE", "以下哪些属于索引失效的常见场景？",
                            List.of("对索引列使用函数", "LIKE 以通配符开头", "隐式类型转换", "等值查询命中索引"), "ABC",
                            "函数、前置模糊匹配与隐式转换都可能导致索引失效；等值查询正常命中。", 15),
                    q("网络", "EASY", "SINGLE", "HTTP 状态码 404 表示？",
                            List.of("成功", "重定向", "资源未找到", "服务器错误"), "C",
                            "404 Not Found 表示请求资源不存在。", 10),
                    q("网络", "MEDIUM", "JUDGE", "TCP 是面向连接的可靠传输协议。",
                            List.of(), "T", "TCP 通过确认、重传与拥塞控制保证可靠传输。", 5),
                    q("算法", "MEDIUM", "SINGLE", "快速排序的平均时间复杂度是？",
                            List.of("O(n)", "O(n log n)", "O(n^2)", "O(log n)"), "B",
                            "快速排序平均 O(n log n)，最坏 O(n^2)。", 10)
            );
            int seeded = 0;
            for (Map<String, Object> item : seeds) {
                insertQuestion(item, ctx);
                seeded++;
            }
            return Map.of("seeded", seeded, "message", "已写入 " + seeded + " 道示例题目");
        }

        public Map<String, Object> createQuestion(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            Map<String, Object> record = normalizeQuestion(cmd.body(), null, ctx);
            long id = nextId("quiz.question");
            record.put("id", id);
            record.put("created_at", System.currentTimeMillis());
            requireDeclaredRules(record);
            store.insert(Q, String.valueOf(id), record);
            return questionView(record, true);
        }

        public Map<String, Object> updateQuestion(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            long id = cmd.requiredLong("id");
            Map<String, Object> existing = requireOwned(Q, id, ctx);
            Map<String, Object> merged = new LinkedHashMap<>(existing);
            merged.putAll(cmd.body());
            Map<String, Object> normalized = normalizeQuestion(merged, existing, ctx);
            normalized.put("id", id);
            normalized.put("created_at", existing.get("created_at"));
            store.update(Q, String.valueOf(id), normalized);
            return questionView(normalized, true);
        }

        public Map<String, Object> deleteQuestion(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            long id = cmd.requiredLong("id");
            requireOwned(Q, id, ctx);
            for (Map<String, Object> exam : listTenant(E, ctx)) {
                if (parseIds(exam.get("question_ids")).contains(id)) {
                    throw new IllegalArgumentException("题目已被试卷引用，无法删除: " + id);
                }
            }
            store.delete(Q, String.valueOf(id));
            return Map.of("deleted", true, "id", id);
        }

        public Map<String, Object> importQuestions(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            Object raw = cmd.body().get("questions");
            if (!(raw instanceof List<?> items) || items.isEmpty()) {
                throw new IllegalArgumentException("questions 必须是非空数组");
            }
            List<Map<String, Object>> records = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                if (!(items.get(i) instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 题格式非法");
                }
                Map<String, Object> input = new LinkedHashMap<>();
                map.forEach((k, v) -> input.put(String.valueOf(k), v));
                try {
                    records.add(normalizeQuestion(input, null, ctx));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 题校验失败: " + e.getMessage());
                }
            }
            List<Long> ids = new ArrayList<>();
            long now = System.currentTimeMillis();
            List<RecordOperation> ops = new ArrayList<>();
            for (Map<String, Object> record : records) {
                long id = nextId("quiz.question");
                record.put("id", id);
                record.put("created_at", now);
                requireDeclaredRules(record);
                ops.add(RecordOperation.insert(Q, String.valueOf(id), record));
                ids.add(id);
            }
            try {
                store.batch(ops); // 批量原子写：任一失败整体回滚，不留半截题库
            } catch (UnsupportedOperationException unsupported) {
                for (RecordOperation op : ops) {
                    store.insert(op.model(), op.id(), op.record()); // 不支持批写的存储逐条降级
                }
            }
            return Map.of("imported", ids.size(), "ids", ids);
        }

        public Map<String, Object> listQuestions(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            String category = cmd.string("category");
            String keyword = cmd.string("keyword");
            List<Map<String, Object>> out = new ArrayList<>();
            List<Map<String, Object>> all = new ArrayList<>(listTenant(Q, ctx));
            all.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("id"))).reversed());
            for (Map<String, Object> r : all) {
                if (category != null && !category.isBlank() && !category.equals(r.get("category"))) {
                    continue;
                }
                if (keyword != null && !keyword.isBlank()
                        && !String.valueOf(r.get("stem")).toLowerCase(Locale.ROOT)
                        .contains(keyword.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                out.add(questionView(r, seesAnswer(ctx)));
            }
            return Map.of("questions", out, "total", out.size());
        }

        public Map<String, Object> questionStats(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            Map<Long, long[]> counts = new LinkedHashMap<>();
            for (Map<String, Object> attempt : listTenant(A, ctx)) {
                if (!"GRADED".equals(attempt.get("status"))) {
                    continue;
                }
                for (Map<String, Object> item : parseDetail(attempt.get("detail"))) {
                    long qid = asLong(item.get("questionId"));
                    long[] pair = counts.computeIfAbsent(qid, k -> new long[2]);
                    pair[0]++;
                    if (Boolean.TRUE.equals(item.get("correct"))) {
                        pair[1]++;
                    }
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> question : listTenant(Q, ctx)) {
                long qid = asLong(question.get("id"));
                long[] pair = counts.getOrDefault(qid, new long[2]);
                double accuracy = pair[0] == 0 ? 0.0 : Math.round(pair[1] * 1000.0 / pair[0]) / 10.0;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("questionId", qid);
                row.put("stem", question.get("stem"));
                row.put("category", question.get("category"));
                row.put("type", question.get("type"));
                row.put("answered", pair[0]);
                row.put("correct", pair[1]);
                row.put("accuracy", accuracy);
                out.add(row);
            }
            out.sort(Comparator.comparingDouble((Map<String, Object> r) -> ((Number) r.get("accuracy")).doubleValue())
                    .thenComparingLong(r -> asLong(r.get("questionId"))));
            return Map.of("questions", out);
        }

        // ---------------------------------------------------------------- 试卷

        public Map<String, Object> createExam(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            String title = requiredText(cmd, "title", "试卷名称");
            String description = cmd.string("description");
            String category = cmd.string("category");
            long duration = cmd.body().containsKey("durationMinutes")
                    ? cmd.requiredLong("durationMinutes") : 30L;
            boolean publish = cmd.booleanValue("publish", true);
            long maxAttempts = cmd.body().get("maxAttempts") == null
                    ? 0L : asLong(cmd.body().get("maxAttempts"));
            if (maxAttempts < 0) {
                throw new IllegalArgumentException("最大答题次数不能为负");
            }
            List<Map<String, Object>> questions = resolveExamQuestions(cmd, ctx);
            if (questions.isEmpty()) {
                throw new IllegalArgumentException("试卷至少需要 1 道题目");
            }
            long totalScore = 0;
            List<Long> ids = new ArrayList<>();
            for (Map<String, Object> q : questions) {
                totalScore += asLong(q.get("score"));
                ids.add(asLong(q.get("id")));
            }
            long passScore = cmd.body().containsKey("passScore")
                    ? cmd.requiredLong("passScore")
                    : (long) Math.ceil(totalScore * 0.6);
            if (passScore < 1 || passScore > totalScore) {
                throw new IllegalArgumentException("及格分必须在 1 到总分 " + totalScore + " 之间");
            }
            if (duration < 1 || duration > 240) {
                throw new IllegalArgumentException("考试时长必须在 1~240 分钟之间");
            }
            long id = nextId("quiz.exam");
            long now = System.currentTimeMillis();
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", id);
            record.put("tenant_id", ctx.tenantId());
            record.put("owner_user_id", ctx.userId());
            record.put("title", title);
            record.put("description", description == null ? "" : description);
            record.put("category", category == null ? "" : category);
            record.put("question_ids", joinIds(ids));
            record.put("question_count", (long) ids.size());
            record.put("total_score", totalScore);
            record.put("pass_score", passScore);
            record.put("duration_minutes", duration);
            record.put("max_attempts", maxAttempts);
            record.put("status", publish ? "PUBLISHED" : "DRAFT");
            record.put("created_at", now);
            record.put("published_at", publish ? now : 0L);
            store.insert(E, String.valueOf(id), record);
            return examView(record);
        }

        public Map<String, Object> publishExam(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            long id = cmd.requiredLong("id");
            Map<String, Object> exam = requireOwned(E, id, ctx);
            if (!"DRAFT".equals(exam.get("status"))) {
                throw new IllegalArgumentException("仅草稿试卷可以发布，当前状态: " + exam.get("status"));
            }
            exam.put("status", "PUBLISHED");
            exam.put("published_at", System.currentTimeMillis());
            store.update(E, String.valueOf(id), exam);
            return examView(exam);
        }

        public Map<String, Object> closeExam(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            long id = cmd.requiredLong("id");
            Map<String, Object> exam = requireOwned(E, id, ctx);
            if ("CLOSED".equals(exam.get("status"))) {
                return examView(exam);
            }
            exam.put("status", "CLOSED");
            store.update(E, String.valueOf(id), exam);
            return examView(exam);
        }

        public Map<String, Object> deleteExam(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            long id = cmd.requiredLong("id");
            requireOwned(E, id, ctx);
            for (Map<String, Object> attempt : listTenant(A, ctx)) {
                if (asLong(attempt.get("exam_id")) == id) {
                    throw new IllegalArgumentException("试卷已有答题记录，无法删除: " + id);
                }
            }
            store.delete(E, String.valueOf(id));
            return Map.of("deleted", true, "id", id);
        }

        // ---------------------------------------------------------------- 答题

        public Map<String, Object> startExam(JsonCommand cmd, BizContext ctx) {
            long examId = cmd.requiredLong("examId");
            Map<String, Object> exam = requireOwned(E, examId, ctx);
            if (!"PUBLISHED".equals(exam.get("status"))) {
                throw new IllegalArgumentException("试卷未发布或已关闭，当前状态: " + exam.get("status"));
            }
            // 单实例内按「租户+用户+试卷」互斥，杜绝并发重复创建进行中答卷与绕过次数上限
            Object lock = startLocks.computeIfAbsent(
                    ctx.tenantId() + ":" + ctx.userId() + ":" + examId, k -> new Object());
            synchronized (lock) {
                return startExamLocked(examId, exam, ctx);
            }
        }

        private Map<String, Object> startExamLocked(long examId, Map<String, Object> exam, BizContext ctx) {
            long now = System.currentTimeMillis();
            int usedAttempts = 0;
            for (Map<String, Object> old : listTenant(A, ctx)) {
                if (asLong(old.get("exam_id")) == examId && Objects.equals(old.get("user_id"), ctx.userId())) {
                    usedAttempts++;
                    if ("IN_PROGRESS".equals(old.get("status"))) {
                        if (now < asLong(old.get("deadline_at"))) {
                            return startView(old, exam, ctx, true);
                        }
                        old.put("status", "EXPIRED");
                        store.update(A, String.valueOf(old.get("id")), old);
                    }
                }
            }
            long maxAttempts = asLong(exam.get("max_attempts"));
            if (maxAttempts > 0 && usedAttempts >= maxAttempts) {
                throw new IllegalArgumentException("已达到该试卷最大答题次数: " + maxAttempts);
            }
            List<Long> qids = parseIds(exam.get("question_ids"));
            long attemptId = nextId("quiz.attempt");
            long deadline = now + asLong(exam.get("duration_minutes")) * 60_000L;
            Map<String, Object> attempt = new LinkedHashMap<>();
            attempt.put("id", attemptId);
            attempt.put("tenant_id", ctx.tenantId());
            attempt.put("user_id", ctx.userId());
            attempt.put("exam_id", examId);
            attempt.put("exam_title", exam.get("title"));
            attempt.put("question_ids", joinIds(qids));
            attempt.put("question_count", (long) qids.size());
            attempt.put("total_score", asLong(exam.get("total_score")));
            attempt.put("pass_score", asLong(exam.get("pass_score")));
            attempt.put("answers", "");
            attempt.put("score", 0L);
            attempt.put("passed", false);
            attempt.put("correct_count", 0L);
            attempt.put("status", "IN_PROGRESS");
            attempt.put("started_at", now);
            attempt.put("deadline_at", deadline);
            attempt.put("submitted_at", 0L);
            attempt.put("duration_sec", 0L);
            attempt.put("detail", "");
            store.insert(A, String.valueOf(attemptId), attempt);
            return startView(attempt, exam, ctx, false);
        }

        /** 草稿自动保存：仅进行中的本人答卷可保存，超时自动置 EXPIRED 并拒绝。 */
        public Map<String, Object> saveDraft(JsonCommand cmd, BizContext ctx) {
            long attemptId = cmd.requiredLong("attemptId");
            Map<String, String> draft = extractAnswers(cmd.body().get("answers"));
            Map<String, Object> attempt = requireOwned(A, attemptId, ctx);
            if (!Objects.equals(attempt.get("user_id"), ctx.userId())) {
                throw new IllegalArgumentException("无权保存他人的答卷");
            }
            String status = String.valueOf(attempt.get("status"));
            if ("GRADED".equals(status)) {
                throw new IllegalArgumentException("答卷已判分，不可修改草稿");
            }
            if ("EXPIRED".equals(status)) {
                throw new IllegalArgumentException("答卷已超时失效");
            }
            long now = System.currentTimeMillis();
            if (now > asLong(attempt.get("deadline_at")) + GRACE_MS) {
                attempt.put("status", "EXPIRED");
                store.update(A, String.valueOf(attemptId), attempt);
                throw new IllegalArgumentException("答题已超时，本次答卷已失效");
            }
            attempt.put("answers", JsonCodec.write(draft));
            long expected = store.versionOf(A, String.valueOf(attemptId));
            if (!store.casUpdate(A, String.valueOf(attemptId), expected, attempt)) {
                throw new IllegalStateException("草稿并发更新冲突，请重试");
            }
            return Map.of("saved", draft.size(), "attemptId", attemptId, "savedAt", now);
        }

        public Map<String, Object> submitExam(JsonCommand cmd, BizContext ctx) {
            long attemptId = cmd.requiredLong("attemptId");
            Map<String, String> submitted = extractAnswers(cmd.body().get("answers"));
            for (int retry = 0; retry < 3; retry++) {
                Map<String, Object> attempt = requireOwned(A, attemptId, ctx);
                if (!Objects.equals(attempt.get("user_id"), ctx.userId())
                        && !"all".equals(ctx.attributes().getOrDefault("hf.dataPerm", "self"))) {
                    throw new IllegalArgumentException("无权提交他人的答卷");
                }
                if ("GRADED".equals(attempt.get("status"))) {
                    return gradedView(attempt);
                }
                if ("EXPIRED".equals(attempt.get("status"))) {
                    throw new IllegalArgumentException("答卷已超时失效，请重新开始答题");
                }
                long now = System.currentTimeMillis();
                if (now > asLong(attempt.get("deadline_at")) + GRACE_MS) {
                    attempt.put("status", "EXPIRED");
                    store.update(A, String.valueOf(attemptId), attempt);
                    throw new IllegalArgumentException("答题已超时，本次答卷已失效");
                }
                long score = 0;
                int correctCount = 0;
                List<Map<String, Object>> detail = new ArrayList<>();
                for (Long qid : parseIds(attempt.get("question_ids"))) {
                    Map<String, Object> question = store.findById(Q, String.valueOf(qid)).orElse(null);
                    if (question == null) {
                        continue;
                    }
                    String type = String.valueOf(question.get("type"));
                    String correctAnswer = normalizeAnswer(type, String.valueOf(question.get("answer")));
                    String userAnswer = normalizeAnswer(type, submitted.get(String.valueOf(qid)));
                    boolean correct = userAnswer != null && userAnswer.equals(correctAnswer);
                    long qScore = asLong(question.get("score"));
                    if (correct) {
                        score += qScore;
                        correctCount++;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("questionId", qid);
                    row.put("type", type);
                    row.put("stem", question.get("stem"));
                    row.put("options", optionsOf(question));
                    row.put("yourAnswer", userAnswer == null ? "" : userAnswer);
                    row.put("correctAnswer", correctAnswer);
                    row.put("correct", correct);
                    row.put("score", correct ? qScore : 0L);
                    row.put("maxScore", qScore);
                    row.put("analysis", question.get("analysis") == null ? "" : question.get("analysis"));
                    detail.add(row);
                }
                long durationSec = Math.max(0, (now - asLong(attempt.get("started_at"))) / 1000L);
                attempt.put("answers", JsonCodec.write(submitted));
                attempt.put("score", score);
                attempt.put("passed", score >= asLong(attempt.get("pass_score")));
                attempt.put("correct_count", (long) correctCount);
                attempt.put("status", "GRADED");
                attempt.put("submitted_at", now);
                attempt.put("duration_sec", durationSec);
                attempt.put("detail", JsonCodec.write(detail));
                // CAS 乐观锁提交：判分为确定性计算，并发交卷冲突时重读重判，避免相互覆盖
                long expected = store.versionOf(A, String.valueOf(attemptId));
                if (store.casUpdate(A, String.valueOf(attemptId), expected, attempt)) {
                    return gradedView(attempt);
                }
            }
            throw new IllegalStateException("答卷并发更新冲突，请稍后重试");
        }

        public Map<String, Object> examResult(JsonCommand cmd, BizContext ctx) {
            long attemptId = cmd.requiredLong("attemptId");
            Map<String, Object> attempt = requireOwned(A, attemptId, ctx);
            if (!Objects.equals(attempt.get("user_id"), ctx.userId())
                    && !"all".equals(ctx.attributes().getOrDefault("hf.dataPerm", "self"))) {
                throw new IllegalArgumentException("无权查看他人的答卷");
            }
            if (!"GRADED".equals(attempt.get("status"))) {
                throw new IllegalArgumentException("答卷尚未完成判分，当前状态: " + attempt.get("status"));
            }
            return gradedView(attempt);
        }

        public Map<String, Object> myAttempts(JsonCommand cmd, BizContext ctx) {
            String status = cmd.string("status");
            int pageNo = (int) asLong(cmd.body().get("pageNo"));
            int pageSize = (int) asLong(cmd.body().get("pageSize"));
            List<Map<String, Object>> all;
            long total;
            BusinessGateway gw = gateway;
            if (gw != null) {
                // 受治理条件查询：过滤（本人答卷 + 状态）与排序（开始时间倒序）与分页下推
                RecordQuery query = RecordQuery.none()
                        .withFilter("user_id", ctx.userId())
                        .withOrder(RecordQuery.Order.desc("started_at"));
                if (status != null && !status.isBlank()) {
                    query = query.withFilter("status", upper(status));
                }
                if (pageNo > 0 && pageSize > 0) {
                    query = query.page(pageNo, pageSize);
                }
                RecordQueryResult result = gw.query("Attempt", query, ctx);
                all = new ArrayList<>(result.items());
                total = result.total();
            } else {
                all = new ArrayList<>();
                for (Map<String, Object> r : listTenant(A, ctx)) {
                    if (!Objects.equals(r.get("user_id"), ctx.userId())) {
                        continue;
                    }
                    if (status != null && !status.isBlank() && !upper(status).equals(r.get("status"))) {
                        continue;
                    }
                    all.add(r);
                }
                all.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("started_at"))).reversed());
                total = all.size();
                if (pageNo > 0 && pageSize > 0) {
                    int from = Math.min((pageNo - 1) * pageSize, all.size());
                    int to = Math.min(from + pageSize, all.size());
                    all = new ArrayList<>(all.subList(from, to));
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : all) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("attemptId", asLong(r.get("id")));
                row.put("examId", asLong(r.get("exam_id")));
                row.put("examTitle", r.get("exam_title"));
                row.put("status", r.get("status"));
                row.put("score", asLong(r.get("score")));
                row.put("totalScore", asLong(r.get("total_score")));
                row.put("passed", Boolean.TRUE.equals(r.get("passed")));
                row.put("startedAt", asLong(r.get("started_at")));
                row.put("submittedAt", r.get("submitted_at"));
                row.put("durationSec", r.get("duration_sec"));
                out.add(row);
            }
            return Map.of("attempts", out, "total", total);
        }

        /** 错题本：聚合本人已判分答卷中做错的题目（错误次数、最近错误时间、正确答案与解析）。 */
        public Map<String, Object> wrongBook(JsonCommand cmd, BizContext ctx) {
            Map<Long, Map<String, Object>> byQuestion = new LinkedHashMap<>();
            for (Map<String, Object> attempt : listTenant(A, ctx)) {
                if (!"GRADED".equals(attempt.get("status"))
                        || !Objects.equals(attempt.get("user_id"), ctx.userId())) {
                    continue;
                }
                long submittedAt = asLong(attempt.get("submitted_at"));
                for (Map<String, Object> item : parseDetail(attempt.get("detail"))) {
                    if (Boolean.TRUE.equals(item.get("correct"))) {
                        continue;
                    }
                    long qid = asLong(item.get("questionId"));
                    Map<String, Object> row = byQuestion.computeIfAbsent(qid, k -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("questionId", qid);
                        m.put("stem", item.get("stem"));
                        m.put("type", item.get("type"));
                        m.put("options", item.get("options"));
                        m.put("correctAnswer", item.get("correctAnswer"));
                        m.put("analysis", item.get("analysis") == null ? "" : item.get("analysis"));
                        m.put("wrongCount", 0L);
                        m.put("myAnswers", new ArrayList<String>());
                        m.put("lastWrongAt", 0L);
                        Map<String, Object> q = store.findById(Q, String.valueOf(qid)).orElse(Map.of());
                        m.put("category", q.get("category") == null ? "" : q.get("category"));
                        return m;
                    });
                    row.put("wrongCount", asLong(row.get("wrongCount")) + 1);
                    @SuppressWarnings("unchecked")
                    List<String> mine = (List<String>) row.get("myAnswers");
                    String ya = String.valueOf(item.get("yourAnswer"));
                    if (!ya.isEmpty() && !mine.contains(ya) && mine.size() < 5) {
                        mine.add(ya);
                    }
                    row.put("lastWrongAt", Math.max(asLong(row.get("lastWrongAt")), submittedAt));
                }
            }
            List<Map<String, Object>> out = new ArrayList<>(byQuestion.values());
            out.sort((a, b) -> {
                int byCount = Long.compare(asLong(b.get("wrongCount")), asLong(a.get("wrongCount")));
                return byCount != 0 ? byCount : Long.compare(asLong(a.get("questionId")), asLong(b.get("questionId")));
            });
            return Map.of("questions", out, "total", out.size());
        }

        /** 成绩排行榜：按试卷统计已判分答卷 Top N（分数降序、用时升序）。 */
        public Map<String, Object> ranking(JsonCommand cmd, BizContext ctx) {
            long examId = cmd.requiredLong("examId");
            int limit = cmd.body().get("limit") == null ? 10 : Math.max(1, Math.min(100, (int) asLong(cmd.body().get("limit"))));
            Map<String, Object> exam = requireOwned(E, examId, ctx);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> a : listTenant(A, ctx)) {
                if (asLong(a.get("exam_id")) != examId || !"GRADED".equals(a.get("status"))) {
                    continue;
                }
                rows.add(a);
            }
            rows.sort((a, b) -> {
                int byScore = Long.compare(asLong(b.get("score")), asLong(a.get("score")));
                if (byScore != 0) {
                    return byScore;
                }
                int byDuration = Long.compare(asLong(a.get("duration_sec")), asLong(b.get("duration_sec")));
                if (byDuration != 0) {
                    return byDuration;
                }
                return Long.compare(asLong(a.get("submitted_at")), asLong(b.get("submitted_at")));
            });
            List<Map<String, Object>> ranking = new ArrayList<>();
            int rank = 0;
            for (Map<String, Object> a : rows) {
                if (ranking.size() >= limit) {
                    break;
                }
                rank++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("rank", rank);
                row.put("userId", a.get("user_id"));
                row.put("score", asLong(a.get("score")));
                row.put("totalScore", asLong(a.get("total_score")));
                row.put("passed", Boolean.TRUE.equals(a.get("passed")));
                row.put("durationSec", a.get("duration_sec"));
                row.put("submittedAt", a.get("submitted_at"));
                ranking.add(row);
            }
            return Map.of("examId", examId, "examTitle", exam.get("title"), "ranking", ranking, "total", rows.size());
        }

        public Map<String, Object> examStats(JsonCommand cmd, BizContext ctx) {
            requireStaff(ctx);
            List<Map<String, Object>> exams = listTenant(E, ctx);
            List<Map<String, Object>> attempts = listTenant(A, ctx);
            long graded = 0;
            long passed = 0;
            long scoreSum = 0;
            long highest = 0;
            Map<Long, long[]> perExam = new LinkedHashMap<>();
            for (Map<String, Object> a : attempts) {
                if (!"GRADED".equals(a.get("status"))) {
                    continue;
                }
                graded++;
                long score = asLong(a.get("score"));
                scoreSum += score;
                highest = Math.max(highest, score);
                if (Boolean.TRUE.equals(a.get("passed"))) {
                    passed++;
                }
                long[] agg = perExam.computeIfAbsent(asLong(a.get("exam_id")), k -> new long[3]);
                agg[0]++;
                agg[1] += score;
                if (Boolean.TRUE.equals(a.get("passed"))) {
                    agg[2]++;
                }
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("examCount", exams.size());
            summary.put("publishedCount", exams.stream().filter(e -> "PUBLISHED".equals(e.get("status"))).count());
            summary.put("attemptCount", attempts.size());
            summary.put("gradedCount", graded);
            summary.put("avgScore", graded == 0 ? 0.0 : Math.round(scoreSum * 10.0 / graded) / 10.0);
            summary.put("passRate", graded == 0 ? 0.0 : Math.round(passed * 1000.0 / graded) / 10.0);
            summary.put("highestScore", highest);
            List<Map<String, Object>> byExam = new ArrayList<>();
            for (Map<String, Object> e : exams) {
                long eid = asLong(e.get("id"));
                long[] agg = perExam.getOrDefault(eid, new long[3]);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("examId", eid);
                row.put("title", e.get("title"));
                row.put("status", e.get("status"));
                row.put("attempts", agg[0]);
                row.put("avgScore", agg[0] == 0 ? 0.0 : Math.round(agg[1] * 10.0 / agg[0]) / 10.0);
                row.put("passRate", agg[0] == 0 ? 0.0 : Math.round(agg[2] * 1000.0 / agg[0]) / 10.0);
                byExam.add(row);
            }
            return Map.of("summary", summary, "exams", byExam);
        }

        /** 试卷列表：教职可见全部状态；学生仅见已发布试卷（不含题目ID）。 */
        public Map<String, Object> listExams(JsonCommand cmd, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> e : listTenant(E, ctx)) {
                boolean staff = isStaff(ctx);
                if (!staff && !"PUBLISHED".equals(e.get("status"))) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", asLong(e.get("id")));
                row.put("title", e.get("title"));
                row.put("description", e.get("description") == null ? "" : e.get("description"));
                row.put("category", e.get("category") == null ? "" : e.get("category"));
                row.put("questionCount", asLong(e.get("question_count")));
                row.put("totalScore", asLong(e.get("total_score")));
                row.put("passScore", asLong(e.get("pass_score")));
                row.put("durationMinutes", asLong(e.get("duration_minutes")));
                row.put("maxAttempts", asLong(e.get("max_attempts")));
                row.put("status", e.get("status"));
                row.put("createdAt", asLong(e.get("created_at")));
                row.put("publishedAt", asLong(e.get("published_at")));
                if (staff) {
                    row.put("questionIds", parseIds(e.get("question_ids")));
                }
                out.add(row);
            }
            out.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("id"))).reversed());
            return Map.of("exams", out, "total", out.size());
        }

        // ---------------------------------------------------------------- 内部工具

        private Map<String, Object> startView(Map<String, Object> attempt, Map<String, Object> exam,
                                              BizContext ctx, boolean resumed) {
            long now = System.currentTimeMillis();
            long remaining = Math.max(0, (asLong(attempt.get("deadline_at")) - now) / 1000L);
            List<Map<String, Object>> questions = new ArrayList<>();
            for (Long qid : parseIds(attempt.get("question_ids"))) {
                Map<String, Object> q = store.findById(Q, String.valueOf(qid)).orElse(null);
                if (q == null) {
                    continue;
                }
                questions.add(questionView(q, false));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("attemptId", asLong(attempt.get("id")));
            out.put("examId", asLong(attempt.get("exam_id")));
            out.put("title", attempt.get("exam_title"));
            out.put("description", exam.get("description") == null ? "" : exam.get("description"));
            out.put("durationMinutes", asLong(exam.get("duration_minutes")));
            out.put("totalScore", asLong(attempt.get("total_score")));
            out.put("passScore", asLong(attempt.get("pass_score")));
            out.put("deadlineAt", asLong(attempt.get("deadline_at")));
            out.put("remainingSeconds", remaining);
            out.put("resumed", resumed);
            out.put("questions", questions);
            Map<String, String> draft = parseAnswers(attempt.get("answers"));
            out.put("draftAnswers", draft);
            return out;
        }

        private Map<String, Object> gradedView(Map<String, Object> attempt) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("attemptId", asLong(attempt.get("id")));
            out.put("examId", asLong(attempt.get("exam_id")));
            out.put("examTitle", attempt.get("exam_title"));
            out.put("score", asLong(attempt.get("score")));
            out.put("totalScore", asLong(attempt.get("total_score")));
            out.put("passScore", asLong(attempt.get("pass_score")));
            out.put("passed", Boolean.TRUE.equals(attempt.get("passed")));
            out.put("correctCount", asLong(attempt.get("correct_count")));
            out.put("questionCount", asLong(attempt.get("question_count")));
            out.put("durationSec", attempt.get("duration_sec"));
            out.put("submittedAt", attempt.get("submitted_at"));
            out.put("detail", parseDetail(attempt.get("detail")));
            return out;
        }

        private Map<String, Object> examView(Map<String, Object> exam) {
            Map<String, Object> out = new LinkedHashMap<>(exam);
            out.put("questionIds", parseIds(exam.get("question_ids")));
            out.remove("question_ids");
            return out;
        }

        private Map<String, Object> questionView(Map<String, Object> q, boolean includeAnswer) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(q.get("id")));
            out.put("category", q.get("category"));
            out.put("difficulty", q.get("difficulty"));
            out.put("type", q.get("type"));
            out.put("stem", q.get("stem"));
            out.put("options", optionsOf(q));
            out.put("score", asLong(q.get("score")));
            out.put("status", q.get("status"));
            if (includeAnswer) {
                out.put("answer", q.get("answer"));
                out.put("analysis", q.get("analysis") == null ? "" : q.get("analysis"));
                out.put("createdAt", q.get("created_at"));
            }
            return out;
        }

        private static Map<String, String> optionsOf(Map<String, Object> q) {
            Map<String, String> options = new LinkedHashMap<>();
            for (String key : List.of("option_a", "option_b", "option_c", "option_d")) {
                Object v = q.get(key);
                if (v != null && !String.valueOf(v).isBlank()) {
                    options.put(key.substring("option_".length()).toUpperCase(Locale.ROOT), String.valueOf(v));
                }
            }
            return options;
        }

        private Map<String, Object> normalizeQuestion(Map<String, Object> input,
                                                      Map<String, Object> existing, BizContext ctx) {
            String type = upper(input.get("type"));
            if (!Set.of("SINGLE", "MULTIPLE", "JUDGE").contains(type)) {
                throw new IllegalArgumentException("题型必须为 SINGLE/MULTIPLE/JUDGE");
            }
            String difficulty = upper(input.get("difficulty"));
            if (!Set.of("EASY", "MEDIUM", "HARD").contains(difficulty)) {
                throw new IllegalArgumentException("难度必须为 EASY/MEDIUM/HARD");
            }
            String category = text(input.get("category"), "分类");
            String stem = text(input.get("stem"), "题干");
            if (stem.length() < 2 || stem.length() > 1000) {
                throw new IllegalArgumentException("题干长度必须在 2~1000 之间");
            }
            long score = asLong(input.get("score"));
            if (score < 1 || score > 100) {
                throw new IllegalArgumentException("分值必须在 1~100 之间");
            }
            List<String> options = extractOptions(input);
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("tenant_id", ctx.tenantId());
            record.put("owner_user_id", ctx.userId());
            record.put("category", category);
            record.put("difficulty", difficulty);
            record.put("type", type);
            record.put("stem", stem);
            String[] keys = {"option_a", "option_b", "option_c", "option_d"};
            for (int i = 0; i < 4; i++) {
                record.put(keys[i], i < options.size() ? options.get(i) : "");
            }
            String answer = normalizeAnswer(type, input.get("answer") == null ? null : String.valueOf(input.get("answer")));
            if (answer == null || answer.isBlank()) {
                throw new IllegalArgumentException("正确答案不能为空");
            }
            if (!"JUDGE".equals(type)) {
                for (char c : answer.toCharArray()) {
                    int idx = c - 'A';
                    if (idx < 0 || idx >= options.size()) {
                        throw new IllegalArgumentException("答案 " + answer + " 超出已填选项范围");
                    }
                }
            }
            if ("MULTIPLE".equals(type) && answer.length() < 2) {
                throw new IllegalArgumentException("多选题至少需要 2 个正确选项");
            }
            record.put("answer", answer);
            record.put("analysis", input.get("analysis") == null ? "" : String.valueOf(input.get("analysis")));
            record.put("score", score);
            record.put("status", input.get("status") == null || String.valueOf(input.get("status")).isBlank()
                    ? "ACTIVE" : upper(input.get("status")));
            if (existing != null && existing.get("status") != null && input.get("status") == null) {
                record.put("status", existing.get("status"));
            }
            return record;
        }

        private static List<String> extractOptions(Map<String, Object> input) {
            List<String> options = new ArrayList<>();
            if (input.get("options") instanceof List<?> list) {
                for (Object o : list) {
                    options.add(o == null ? "" : String.valueOf(o).trim());
                }
            } else {
                for (String key : List.of("option_a", "option_b", "option_c", "option_d")) {
                    Object v = input.get(key);
                    options.add(v == null ? "" : String.valueOf(v).trim());
                }
            }
            while (!options.isEmpty() && options.get(options.size() - 1).isEmpty()) {
                options.remove(options.size() - 1);
            }
            return options;
        }

        private Map<String, Object> insertQuestion(Map<String, Object> seed, BizContext ctx) {
            Map<String, Object> input = new LinkedHashMap<>(seed);
            Map<String, Object> record = normalizeQuestion(input, null, ctx);
            long id = nextId("quiz.question");
            record.put("id", id);
            record.put("created_at", System.currentTimeMillis());
            requireDeclaredRules(record);
            store.insert(Q, String.valueOf(id), record);
            return record;
        }

        /** 声明式规则复用：写入前经 BusinessGateway 按 models.json 的 rules 兜底校验（未绑定网关时跳过）。 */
        private void requireDeclaredRules(Map<String, Object> record) {
            BusinessGateway gw = gateway;
            if (gw != null) {
                gw.validate("Question", record);
            }
        }

        private static Map<String, Object> q(String category, String difficulty, String type, String stem,
                                             List<String> options, String answer, String analysis, long score) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("category", category);
            m.put("difficulty", difficulty);
            m.put("type", type);
            m.put("stem", stem);
            m.put("options", options);
            m.put("answer", answer);
            m.put("analysis", analysis);
            m.put("score", score);
            m.put("status", "ACTIVE");
            return m;
        }

        private List<Map<String, Object>> resolveExamQuestions(JsonCommand cmd, BizContext ctx) {
            // 题库是租户共享资源（学生要答他人出的题），此处必须租户级读取，
            // 不能走调用者行级权限的网关查询（self 权限会漏掉他人出的题）
            List<Map<String, Object>> active = new ArrayList<>();
            for (Map<String, Object> q : listTenant(Q, ctx)) {
                if ("ACTIVE".equals(q.get("status"))) {
                    active.add(q);
                }
            }
            Object rawIds = cmd.body().get("questionIds");
            if (rawIds instanceof List<?> list && !list.isEmpty()) {
                List<Map<String, Object>> chosen = new ArrayList<>();
                for (Object item : list) {
                    long qid = asLong(item);
                    Map<String, Object> found = active.stream()
                            .filter(q -> asLong(q.get("id")) == qid)
                            .findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("题目不存在或已停用: " + qid));
                    chosen.add(found);
                }
                return chosen;
            }
            String category = cmd.string("category");
            String difficulty = cmd.string("difficulty");
            List<Map<String, Object>> pool = new ArrayList<>();
            for (Map<String, Object> q : active) {
                if (category != null && !category.isBlank() && !category.equals(q.get("category"))) {
                    continue;
                }
                if (difficulty != null && !difficulty.isBlank()
                        && !difficulty.equalsIgnoreCase(String.valueOf(q.get("difficulty")))) {
                    continue;
                }
                pool.add(q);
            }
            int count = cmd.body().containsKey("count") ? (int) cmd.requiredLong("count") : pool.size();
            if (count < 1) {
                throw new IllegalArgumentException("题目数量必须 >= 1");
            }
            if (pool.size() < count) {
                throw new IllegalArgumentException("符合条件的题目不足：需要 " + count + "，实际 " + pool.size());
            }
            java.util.Collections.shuffle(pool);
            return new ArrayList<>(pool.subList(0, count));
        }

        private Map<String, Object> requireOwned(String table, long id, BizContext ctx) {
            Map<String, Object> record = store.findById(table, String.valueOf(id))
                    .orElseThrow(() -> new IllegalArgumentException("记录不存在: " + id));
            if (!Objects.equals(String.valueOf(record.get("tenant_id")), ctx.tenantId())) {
                throw new IllegalArgumentException("记录不存在或无权访问: " + id);
            }
            return new LinkedHashMap<>(record);
        }

        private List<Map<String, Object>> listTenant(String table, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : store.findAll(table)) {
                if (Objects.equals(String.valueOf(r.get("tenant_id")), ctx.tenantId())) {
                    out.add(r);
                }
            }
            return out;
        }

        /** 教职身份（教师/管理员）：data:all；学生为 data:self。 */
        private static boolean isStaff(BizContext ctx) {
            return "all".equals(ctx.attributes().getOrDefault("hf.dataPerm", "self"));
        }

        /** 敏感答案可见性：教职且具备列级 columns:all（助教/监考等无敏感列权限者看不到答案）。 */
        private static boolean seesAnswer(BizContext ctx) {
            return isStaff(ctx) && "all".equals(ctx.attributes().getOrDefault("hf.columnPerm", "base"));
        }

        private static void requireStaff(BizContext ctx) {
            if (!isStaff(ctx)) {
                throw new IllegalArgumentException("仅教师/管理员可执行此操作");
            }
        }

        private static long maxId(RecordStorePort store, String table) {
            long max = 0;
            for (Map<String, Object> r : store.findAll(table)) {
                max = Math.max(max, asLong(r.get("id")));
            }
            return max;
        }

        @SuppressWarnings("unchecked")
        private static Map<String, String> parseAnswers(Object raw) {
            Map<String, String> out = new LinkedHashMap<>();
            if (raw == null || String.valueOf(raw).isBlank()) {
                return out;
            }
            try {
                Object parsed = JsonCodec.parse(String.valueOf(raw));
                if (parsed instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> e : map.entrySet()) {
                        if (e.getValue() != null) {
                            out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // 草稿解析失败按空处理
            }
            return out;
        }

        private static Map<String, String> extractAnswers(Object raw) {
            Map<String, String> out = new LinkedHashMap<>();
            if (raw instanceof Map<?, ?> map) {
                map.forEach((k, v) -> {
                    if (v != null) {
                        if (v instanceof List<?> list) {
                            StringBuilder sb = new StringBuilder();
                            for (Object o : list) {
                                sb.append(o == null ? "" : String.valueOf(o));
                            }
                            out.put(String.valueOf(k), sb.toString());
                        } else {
                            out.put(String.valueOf(k), String.valueOf(v));
                        }
                    }
                });
            }
            return out;
        }

        static String normalizeAnswer(String type, String raw) {
            if (raw == null) {
                return null;
            }
            String text = raw.trim().toUpperCase(Locale.ROOT);
            if (text.isEmpty()) {
                return null;
            }
            if ("JUDGE".equals(type)) {
                if (Set.of("T", "TRUE", "对", "正确", "√", "1", "YES").contains(text)) {
                    return "T";
                }
                if (Set.of("F", "FALSE", "错", "错误", "×", "0", "NO").contains(text)) {
                    return "F";
                }
                return text;
            }
            if ("SINGLE".equals(type)) {
                return text.length() == 1 && text.charAt(0) >= 'A' && text.charAt(0) <= 'D' ? text : null;
            }
            // MULTIPLE
            TreeSet<Character> chars = new TreeSet<>();
            for (char c : text.toCharArray()) {
                if (c >= 'A' && c <= 'D') {
                    chars.add(c);
                } else if (!Character.isWhitespace(c) && c != ',' && c != '，' && c != '、' && c != ';') {
                    return null;
                }
            }
            if (chars.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            chars.forEach(sb::append);
            return sb.toString();
        }

        private static String upper(Object value) {
            return value == null ? "" : String.valueOf(value).trim().toUpperCase(Locale.ROOT);
        }

        private static String text(Object value, String name) {
            if (value == null || String.valueOf(value).trim().isEmpty()) {
                throw new IllegalArgumentException(name + "不能为空");
            }
            return String.valueOf(value).trim();
        }

        private static String requiredText(JsonCommand cmd, String key, String label) {
            Object v = cmd.body().get(key);
            if (v == null || String.valueOf(v).trim().isEmpty()) {
                throw new IllegalArgumentException(label + "不能为空");
            }
            return String.valueOf(v).trim();
        }

        private static List<Long> parseIds(Object raw) {
            List<Long> ids = new ArrayList<>();
            if (raw == null) {
                return ids;
            }
            for (String part : String.valueOf(raw).split(",")) {
                String p = part.trim();
                if (!p.isEmpty()) {
                    ids.add(Long.parseLong(p));
                }
            }
            return ids;
        }

        private static String joinIds(List<Long> ids) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(ids.get(i));
            }
            return sb.toString();
        }

        @SuppressWarnings("unchecked")
        private static List<Map<String, Object>> parseDetail(Object raw) {
            if (raw == null || String.valueOf(raw).isBlank()) {
                return List.of();
            }
            try {
                Object parsed = JsonCodec.parse(String.valueOf(raw));
                if (parsed instanceof List<?> list) {
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> map) {
                            out.add((Map<String, Object>) map);
                        }
                    }
                    return out;
                }
            } catch (RuntimeException ignored) {
                // 明细解析失败按空处理
            }
            return List.of();
        }

        private static long asLong(Object value) {
            if (value instanceof Number n) {
                return n.longValue();
            }
            if (value instanceof String s && !s.isBlank()) {
                try {
                    return Long.parseLong(s.trim());
                } catch (NumberFormatException ignored) {
                    return 0L;
                }
            }
            return 0L;
        }
    }
}
