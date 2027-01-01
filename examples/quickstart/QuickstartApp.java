import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.control.governance.DataMaskingPolicy;
import io.github.xiaoyi0424.hyperflow.domain.command.Command;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「只写业务即可运行/部署」最小示例：
 *   1) 模型声明：examples/quickstart/models.json（JSON 配置，含字段校验规则与缓存 TTL）
 *   2) 业务动作：本文件仅包含业务逻辑（BusinessHandler），不含任何基础设施代码
 *
 * 运行（在仓库根目录，先 bash scripts/build-runnable-jar.sh 生成 dist/hyperflow-demo.jar）：
 *   java -cp dist/hyperflow-demo.jar examples/quickstart/QuickstartApp.java 8080
 *
 * 调用示例：
 *   POST /api/t_product                 {"id":1,"owner_user_id":"alice","name":"phone","price":99.5,"status":"PAID"}
 *   GET  /api/t_product/1
 *   POST /actions/product.health        {"echo":"hi"}
 *   POST /actions/product.rename        {"id":1,"name":"new-name"}
 */
public final class QuickstartApp {

    private QuickstartApp() {
    }

    /** 强类型业务命令：由解码器从 JSON 转换。 */
    public record RenameProduct(long id, String name) implements Command {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path modelConfig = args.length > 1 ? Path.of(args[1])
                : Files.isRegularFile(Path.of("models.json")) ? Path.of("models.json")
                : Path.of("examples/quickstart/models.json");

        // 动作 1：通用 JSON 命令
        BusinessHandler<JsonCommand, Map<String, Object>> health = (cmd, ctx) -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("tenant", ctx.tenantId());
            out.put("user", ctx.userId());
            out.put("echo", cmd.string("echo"));
            return out;
        };

        // 动作 2：强类型命令
        BusinessHandler<RenameProduct, Map<String, Object>> rename = (cmd, ctx) ->
                Map.of("id", cmd.id(), "renamedTo", cmd.name());

        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfig(modelConfig)
                .withMasker(new DataMaskingPolicy(Map.of("note", DataMaskingPolicy.DataLevel.SECRET)))
                .withFileStore(Path.of("data/quickstart"))
                .withAction("product.health", health)
                .withAction("product.rename", rename,
                        json -> new RenameProduct(json.requiredLong("id"), json.requiredString("name")))
                .start(port);

        System.out.println("Quickstart listening: http://127.0.0.1:" + app.port());
        System.out.println("  CRUD:    POST/GET /api/t_product");
        System.out.println("  Actions: POST /actions/product.health | POST /actions/product.rename");
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        Thread.currentThread().join();
    }
}
