package io.github.xiaoyi0424.hyperflow.plugins.ai;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 真实 LLM 适配器契约、超时/配额与降级测试。 */
class LlmAiModelAdapterTest {

    @Test
    void parsesOpenAiCompatibleResponseAndFallsBackOnFailure() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/generate", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int n = calls.incrementAndGet();
            byte[] body;
            int status;
            if (n == 1) {
                status = 200;
                body = ("{\"choices\":[{\"message\":{\"content\":"
                        + "\"{\\\"modelName\\\":\\\"Refund\\\",\\\"expectedQps\\\":120,\\\"fields\\\":[]}\"}}]}")
                        .getBytes(StandardCharsets.UTF_8);
            } else if (n == 2) {
                status = 503;
                body = "{\"error\":\"overloaded\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                status = 200;
                body = ("{\"content\":\"" + "x".repeat(300) + "\"}").getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/generate";
            LlmAiModelAdapter.LlmConfig config = new LlmAiModelAdapter.LlmConfig(
                    endpoint, "test-model", "secret", Duration.ofSeconds(2), 4096, 256);
            LlmAiModelAdapter adapter = new LlmAiModelAdapter(config);

            String first = adapter.generate("生成退款模型");
            assertFalse(adapter.lastCallDegraded(), "LLM 正常响应不应降级: " + adapter.lastError());
            assertTrue(first.contains("\"modelName\":\"Refund\""));

            String structured = "model: Refund\ntenantScoped: true\ndataPermField: owner_user_id\n"
                    + "expectedQps: 100\nfields: id:LONG:pk, owner_user_id:STRING:required";
            String degraded = adapter.generate(structured);
            assertTrue(adapter.lastCallDegraded(), "503 应触发降级");
            assertTrue(adapter.lastError().contains("503"));
            assertTrue(degraded.contains("\"modelName\":\"Refund\""), "结构化需求降级为确定性草案");

            String quotaExceeded = adapter.generate(structured);
            assertTrue(adapter.lastCallDegraded(), "超输出配额应触发降级");
            assertTrue(adapter.lastError().contains("quota"));
            assertTrue(quotaExceeded.contains("\"modelName\":\"Refund\""));

            String naturalLanguageFailure = adapter.generate("请帮我生成一个自然语言描述的退款模块");
            assertTrue(adapter.lastCallDegraded());
            assertTrue(naturalLanguageFailure.contains("AI_LLM_UNAVAILABLE"),
                    "模型不可用且降级器无法解析时应返回明确错误，不产出伪造草案");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void configRejectsInvalidEndpointAndQuota() {
        assertThrows(IllegalArgumentException.class,
                () -> LlmAiModelAdapter.LlmConfig.of("ftp://invalid", "m", "", 1000));
        assertThrows(IllegalArgumentException.class,
                () -> LlmAiModelAdapter.LlmConfig.of("http://127.0.0.1", "m", "", 0));
    }
}
