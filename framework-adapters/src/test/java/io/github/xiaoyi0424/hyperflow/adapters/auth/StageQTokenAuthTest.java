package io.github.xiaoyi0424.hyperflow.adapters.auth;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaoyi0424.hyperflow.action.auth.JwtTokenService;
import io.github.xiaoyi0424.hyperflow.adapters.http.CrudHttpAdapter;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.auth.Identity;
import io.github.xiaoyi0424.hyperflow.spi.stability.StabilityStage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 Q 验收：JWT 令牌校验接入 HTTP 入口（无有效 token 即 401）。 */
class StageQTokenAuthTest {

    private HttpServer server;
    private String validToken;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private CrudHttpAdapter adapter() {
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required())));
        JwtTokenService jwt = new JwtTokenService("secret", 3600);
        Identity identity = new Identity("alice", "t1", java.util.Set.of(), java.util.Set.of());
        validToken = jwt.issue(identity);
        UnifiedTokenVerifier verifier = new UnifiedTokenVerifier(jwt, null);
        return new CrudHttpAdapter(new InMemoryExecutionPlanStore(),
                new io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine(
                        new InMemoryRecordStore(), new AttributePermissionProvider()),
                List.<StabilityStage>of())
                .withTokenVerifier(verifier);
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void missingTokenGets401AndValidTokenGets200() throws Exception {
        var adapter = adapter();
        adapter.register(new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required()))));
        server = adapter.start(0);
        HttpClient client = HttpClient.newHttpClient();

        HttpResponse<String> noToken = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/t_order"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, noToken.statusCode(), "无 token 时 401");

        HttpResponse<String> withToken = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/t_order"))
                .header("Authorization", "Bearer " + validToken)
                .header("X-Tenant-Id", "t1").header("X-User-Id", "alice")
                .header("X-Data-Perm", "self").header("X-Column-Perm", "all")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, withToken.statusCode());
    }

    @Test
    void tamperedTokenGets401() throws Exception {
        var adapter = adapter();
        adapter.register(new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required()))));
        server = adapter.start(0);
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> tampered = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/t_order"))
                .header("Authorization", "Bearer " + validToken.substring(0, validToken.length() - 2) + "xx")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, tampered.statusCode(), "篡改 token 拒绝");
    }
}
