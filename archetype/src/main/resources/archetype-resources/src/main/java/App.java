package ${package};

import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;

import java.nio.file.Path;
import java.util.Map;

/**
 * 由 HyperFlow Maven archetype 生成的业务应用入口。
 * 只写业务模型（models.json）与业务动作（BusinessHandler），
 * 其余底座能力由框架自动装配。
 */
public final class App {
    private App() {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;

        BusinessHandler<JsonCommand, Map<String, Object>> ping =
                (cmd, ctx) -> Map.of("ok", true, "tenant", ctx.tenantId(), "user", ctx.userId());

        HyperFlowApplication.builder()
                .withModelConfig(Path.of("models.json"))
                .withFileStore(Path.of("data/app"))
                .withAction("app.ping", ping)
                .start(port);
    }
}
