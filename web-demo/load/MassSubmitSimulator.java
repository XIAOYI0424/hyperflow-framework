import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HyperFlow 测试业务 · 大量数据提交模拟器（单文件 JDK 21，零第三方依赖）。
 *
 * <p>面向硬件一般的测试服务器：默认低并发、低速率、分批停顿、失败退避重试；
 * 支持 --total/--concurrency/--delay-ms/--batch-size/--batch-pause-ms/--timeout-ms 精细限流。
 *
 * <pre>
 * 运行（无需编译）：
 *   java web-demo/load/MassSubmitSimulator.java --base http://127.0.0.1:8080 --total 200 --concurrency 2
 *
 * 常用参数：
 *   --base URL            服务根地址，默认 http://127.0.0.1:8080
 *   --total N             提交总量，默认 200（弱服务器建议 ≤ 500）
 *   --concurrency N       并发数，默认 2（弱服务器建议 ≤ 4）
 *   --delay-ms N          每个请求后的休眠毫秒，默认 20
 *   --batch-size N        每批请求数，默认 50；每批后停顿 --batch-pause-ms
 *   --batch-pause-ms N    批间停顿毫秒，默认 300
 *   --timeout-ms N        单请求超时毫秒，默认 4000
 *   --mode M              create（默认）| mixed（80% 创建 + 20% 列表）| list（只查列表）
 *   --tenant / --user     请求头 X-Tenant-Id / X-User-Id，默认 t1 / loadtest
 *   --data-perm / --column-perm  默认 self / all
 *   --start-id N          起始订单 ID，默认取当前毫秒时间戳（避免与已有数据冲突）
 *   --max-retries N       429/503/504/网络错误重试次数，默认 3（指数退避）
 *   --cleanup             结束后按创建顺序清理本次提交的订单（DELETE，保护弱服务器磁盘）
 *   --progress-every N    进度打印间隔（请求数），默认 50
 *   --help                打印帮助
 * </pre>
 */
public final class MassSubmitSimulator {

    public static void main(String[] args) {
        Config cfg;
        try {
            cfg = Config.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("参数错误: " + e.getMessage());
            System.err.println("使用 --help 查看用法");
            System.exit(1);
            return;
        }
        if (cfg.help) {
            Config.printHelp();
            return;
        }
        int code = new MassSubmitSimulator().run(cfg);
        System.exit(code);
    }

    private int run(Config cfg) {
        String base = cfg.base.endsWith("/") ? cfg.base.substring(0, cfg.base.length() - 1) : cfg.base;
        System.out.printf(Locale.ROOT,
                "== HyperFlow 大量数据提交模拟器 ==%n"
                        + "服务: %s  模式: %s  总量: %d  并发: %d  间隔: %dms  批: %d / 停 %dms  超时: %dms%n",
                base, cfg.mode, cfg.total, cfg.concurrency, cfg.delayMs, cfg.batchSize, cfg.batchPauseMs,
                cfg.timeoutMs);
        if (cfg.concurrency > 8 || cfg.total > 2000) {
            System.out.println("提示: 当前参数偏高，弱硬件服务器可能出现超时/限流；建议先用小参数试探。");
        }

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(cfg.timeoutMs))
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        // 启动前健康检查（不可达直接退出，避免无意义刷请求）
        if (!healthCheck(client, cfg, base)) {
            System.err.println("服务不可达或未就绪: " + base + "/health/ready");
            return 1;
        }

        long startNanos = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(cfg.concurrency, r -> {
            Thread t = new Thread(r, "mass-submit-worker");
            t.setDaemon(true);
            return t;
        });
        AtomicLong processed = new AtomicLong();
        AtomicLong ok = new AtomicLong();
        AtomicLong failed = new AtomicLong();
        AtomicInteger latencyIdx = new AtomicInteger();
        long[] latenciesMicros = new long[cfg.total];
        List<Long> createdIds = new ArrayList<>(cfg.mode.equals("list") ? 0 : cfg.total);
        Object createdLock = new Object();
        AtomicInteger nextIndex = new AtomicInteger();
        CountDownLatch latch = new CountDownLatch(cfg.total);

        for (int w = 0; w < cfg.concurrency; w++) {
            pool.execute(() -> {
                int inBatch = 0;
                while (true) {
                    int i = nextIndex.getAndIncrement();
                    if (i >= cfg.total) {
                        break;
                    }
                    try {
                        long t0 = System.nanoTime();
                        boolean isList = cfg.mode.equals("list")
                                || (cfg.mode.equals("mixed") && ThreadLocalRandom.current().nextInt(100) < 20);
                        boolean success;
                        if (isList) {
                            success = sendList(client, cfg, base);
                        } else {
                            long id = cfg.startId + i;
                            success = sendCreate(client, cfg, base, id);
                            if (success) {
                                synchronized (createdLock) {
                                    createdIds.add(id);
                                }
                            }
                        }
                        long micros = (System.nanoTime() - t0) / 1000L;
                        int li = latencyIdx.getAndIncrement();
                        if (li < latenciesMicros.length) {
                            latenciesMicros[li] = micros;
                        }
                        if (success) {
                            ok.incrementAndGet();
                        } else {
                            failed.incrementAndGet();
                        }
                        processed.incrementAndGet();
                        inBatch++;
                        if (cfg.delayMs > 0) {
                            sleepMillis(cfg.delayMs);
                        }
                        if (inBatch >= cfg.batchSize) {
                            inBatch = 0;
                            sleepMillis(cfg.batchPauseMs);
                        }
                    } catch (RuntimeException e) {
                        failed.incrementAndGet();
                        processed.incrementAndGet();
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }

        // 进度输出（在调用线程轮询）
        while (true) {
            try {
                if (latch.await(500, TimeUnit.MILLISECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            long done = processed.get();
            if (done > 0 && done % cfg.progressEvery < cfg.concurrency) {
                System.out.printf(Locale.ROOT, "  进度 %d/%d  成功=%d  失败=%d%n",
                        done, cfg.total, ok.get(), failed.get());
            }
        }
        pool.shutdown();
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        long elapsedMs = Math.max(1, (System.nanoTime() - startNanos) / 1_000_000L);
        int recorded = Math.min(latencyIdx.get(), latenciesMicros.length);
        long[] sorted = Arrays.copyOf(latenciesMicros, recorded);
        Arrays.sort(sorted);
        System.out.printf(Locale.ROOT,
                "== 完成 ==%n"
                        + "总量=%d  成功=%d  失败=%d  耗时=%.2fs  吞吐=%.1f req/s%n"
                        + "延迟 ms: avg=%.1f  p50=%.1f  p95=%.1f  p99=%.1f  max=%.1f%n",
                cfg.total, ok.get(), failed.get(), elapsedMs / 1000.0,
                processed.get() * 1000.0 / elapsedMs,
                pct(sorted, 0.50), pct(sorted, 0.50), pct(sorted, 0.95), pct(sorted, 0.99),
                recorded == 0 ? 0.0 : sorted[recorded - 1] / 1000.0);

        if (cfg.cleanup && !createdIds.isEmpty()) {
            System.out.println("== 清理本次提交的订单 (" + createdIds.size() + " 条) ==");
            int deleted = 0;
            for (Long id : createdIds) {
                if (sendDelete(client, cfg, base, id)) {
                    deleted++;
                }
                if (cfg.delayMs > 0) {
                    sleepMillis(cfg.delayMs);
                }
            }
            System.out.println("清理完成: 删除 " + deleted + "/" + createdIds.size());
        }

        if (failed.get() == 0 && ok.get() > 0) {
            return 0;
        }
        return failed.get() == cfg.total ? 1 : 2;
    }

    private static double pct(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0;
        }
        int idx = Math.min(sorted.length - 1, (int) Math.floor(p * (sorted.length - 1)));
        return sorted[idx] / 1000.0;
    }

    private static boolean healthCheck(HttpClient client, Config cfg, String base) {
        for (String path : new String[]{"/health/live", "/health/ready"}) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                        .timeout(Duration.ofMillis(cfg.timeoutMs)).GET().build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    System.err.println("健康检查失败 " + path + " -> HTTP " + resp.statusCode()
                            + " " + resp.body());
                    return false;
                }
            } catch (IOException e) {
                System.err.println("健康检查异常 " + path + " -> " + e.getMessage());
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static boolean sendCreate(HttpClient client, Config cfg, String base, long id) {
        String payload = "{\"id\":" + id
                + ",\"owner_user_id\":\"" + escape(cfg.user) + "\""
                + ",\"amount\":" + round2(ThreadLocalRandom.current().nextDouble(10, 1000))
                + ",\"status\":\"" + (ThreadLocalRandom.current().nextInt(100) < 80 ? "PENDING" : "PAID") + "\""
                + ",\"internal_note\":\"mass-sim\"}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                .timeout(Duration.ofMillis(cfg.timeoutMs))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", cfg.tenant)
                .header("X-User-Id", cfg.user)
                .header("X-Data-Perm", cfg.dataPerm)
                .header("X-Column-Perm", cfg.columnPerm)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        int status = sendWithRetry(client, req, cfg);
        return status == 201 || status == 200;
    }

    private static boolean sendList(HttpClient client, Config cfg, String base) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/t_order"))
                .timeout(Duration.ofMillis(cfg.timeoutMs))
                .header("X-Tenant-Id", cfg.tenant)
                .header("X-User-Id", cfg.user)
                .header("X-Data-Perm", cfg.dataPerm)
                .header("X-Column-Perm", cfg.columnPerm)
                .GET().build();
        return sendWithRetry(client, req, cfg) == 200;
    }

    private static boolean sendDelete(HttpClient client, Config cfg, String base, long id) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/t_order/" + id))
                .timeout(Duration.ofMillis(cfg.timeoutMs))
                .header("X-Tenant-Id", cfg.tenant)
                .header("X-User-Id", cfg.user)
                .header("X-Data-Perm", cfg.dataPerm)
                .header("X-Column-Perm", cfg.columnPerm)
                .DELETE().build();
        int status = sendWithRetry(client, req, cfg);
        return status == 204 || status == 200;
    }

    /** 发送并针对 429/503/504 与网络异常做有限次指数退避重试。返回最终 HTTP 状态；全部失败返回 -1。 */
    private static int sendWithRetry(HttpClient client, HttpRequest req, Config cfg) {
        long backoff = 100L;
        for (int attempt = 1; attempt <= cfg.maxRetries + 1; attempt++) {
            try {
                HttpResponse<Void> resp = client.send(req, HttpResponse.BodyHandlers.discarding());
                int status = resp.statusCode();
                if ((status == 429 || status == 500 || status == 503 || status == 504)
                        && attempt <= cfg.maxRetries) {
                    sleepMillis(backoff);
                    backoff = Math.min(backoff * 2, 2000L);
                    continue;
                }
                return status;
            } catch (IOException e) {
                if (attempt > cfg.maxRetries) {
                    return -1;
                }
                sleepMillis(backoff);
                backoff = Math.min(backoff * 2, 2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        return -1;
    }

    private static void sleepMillis(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 命令行参数。 */
    private static final class Config {
        String base = "http://127.0.0.1:8080";
        int total = 200;
        int concurrency = 2;
        int delayMs = 20;
        int batchSize = 50;
        int batchPauseMs = 300;
        int timeoutMs = 4000;
        int maxRetries = 3;
        String mode = "create";
        String tenant = "t1";
        String user = "loadtest";
        String dataPerm = "self";
        String columnPerm = "all";
        long startId = System.currentTimeMillis();
        boolean cleanup = false;
        int progressEvery = 50;
        boolean help = false;

        static Config parse(String[] args) {
            Config c = new Config();
            if (args == null) {
                return c;
            }
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if ("--help".equals(arg) || "-h".equals(arg)) {
                    c.help = true;
                    return c;
                }
                if ("--cleanup".equals(arg)) {
                    c.cleanup = true;
                    continue;
                }
                if (!arg.startsWith("--")) {
                    throw new IllegalArgumentException("未知参数: " + arg);
                }
                String key;
                String value;
                int eq = arg.indexOf('=');
                if (eq > 0) {
                    key = arg.substring(2, eq);
                    value = arg.substring(eq + 1);
                } else {
                    key = arg.substring(2);
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("参数缺少取值: " + arg);
                    }
                    value = args[++i];
                }
                switch (key) {
                    case "base" -> c.base = value;
                    case "total" -> c.total = positiveInt(key, value, 1_000_000);
                    case "concurrency" -> c.concurrency = positiveInt(key, value, 32);
                    case "delay-ms" -> c.delayMs = nonNegativeInt(key, value);
                    case "batch-size" -> c.batchSize = positiveInt(key, value, 100_000);
                    case "batch-pause-ms" -> c.batchPauseMs = nonNegativeInt(key, value);
                    case "timeout-ms" -> c.timeoutMs = positiveInt(key, value, 600_000);
                    case "max-retries" -> c.maxRetries = nonNegativeInt(key, value);
                    case "mode" -> {
                        if (!value.equals("create") && !value.equals("mixed") && !value.equals("list")) {
                            throw new IllegalArgumentException("--mode 只支持 create|mixed|list");
                        }
                        c.mode = value;
                    }
                    case "tenant" -> c.tenant = value;
                    case "user" -> c.user = value;
                    case "data-perm" -> c.dataPerm = value;
                    case "column-perm" -> c.columnPerm = value;
                    case "start-id" -> c.startId = Long.parseLong(value);
                    case "progress-every" -> c.progressEvery = positiveInt(key, value, 1_000_000);
                    default -> throw new IllegalArgumentException("未知参数: --" + key);
                }
            }
            return c;
        }

        private static int positiveInt(String key, String v, int max) {
            try {
                int n = Integer.parseInt(v);
                if (n < 1 || n > max) {
                    throw new IllegalArgumentException("--" + key + " 必须在 1~" + max + " 之间");
                }
                return n;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + key + " 必须是整数");
            }
        }

        private static int nonNegativeInt(String key, String v) {
            try {
                int n = Integer.parseInt(v);
                if (n < 0) {
                    throw new IllegalArgumentException("--" + key + " 不能为负数");
                }
                return n;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + key + " 必须是整数");
            }
        }

        static void printHelp() {
            System.out.println("""
                    HyperFlow 大量数据提交模拟器（单文件 JDK 21，零依赖）

                    用法:
                      java MassSubmitSimulator.java --base http://HOST:PORT [选项]

                    选项:
                      --base URL             服务根地址，默认 http://127.0.0.1:8080
                      --total N              提交总量，默认 200（弱服务器建议 ≤ 500）
                      --concurrency N        并发数，默认 2（弱服务器建议 ≤ 4）
                      --delay-ms N           每个请求后的休眠毫秒，默认 20
                      --batch-size N         每批请求数，默认 50
                      --batch-pause-ms N     每批后停顿毫秒，默认 300（弱服务器保护）
                      --timeout-ms N         单请求超时毫秒，默认 4000
                      --mode M               create | mixed | list，默认 create
                      --tenant / --user      请求头 X-Tenant-Id / X-User-Id，默认 t1 / loadtest
                      --data-perm / --column-perm  默认 self / all
                      --start-id N           起始订单 ID，默认当前毫秒时间戳
                      --max-retries N        429/5xx/网络错误重试次数，默认 3（指数退避）
                      --progress-every N     进度打印间隔，默认 50
                      --cleanup              结束后清理本次提交的订单（DELETE）
                      --help                 打印本帮助

                    示例（弱硬件保守参数）:
                      java web-demo/load/MassSubmitSimulator.java --base http://127.0.0.1:8080 --total 100 --concurrency 2 --delay-ms 50 --cleanup
                    """);
        }
    }
}
