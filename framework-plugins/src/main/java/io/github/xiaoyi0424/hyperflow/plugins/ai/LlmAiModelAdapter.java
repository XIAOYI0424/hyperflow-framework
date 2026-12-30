package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.ai.AiModel;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 真实大模型适配器（AiModel SPI，纯 JDK HttpClient）。
 *
 * <p>支持 OpenAI 兼容的 {@code choices[0].message.content} 与简化的 {@code content} 响应；
 * 带连接/读取超时、提示词与输出配额；失败（网络/超时/超限/非法响应）时降级到确定性
 * {@code fallback}（默认 {@link RuleBasedAiModel}），并记录 {@link #lastCallDegraded()}。
 * 模型输出始终视为不可信草案，仍须经元数据校验与人工 review。
 */
public final class LlmAiModelAdapter implements AiModel {

    public record LlmConfig(String endpoint, String model, String apiKey,
                            Duration timeout, int maxPromptChars, int maxOutputChars) {
        public LlmConfig {
            if (endpoint == null || !(endpoint.startsWith("http://") || endpoint.startsWith("https://"))) {
                throw new IllegalArgumentException("endpoint must be http(s)");
            }
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("model is required");
            }
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            if (maxPromptChars < 1 || maxOutputChars < 1) {
                throw new IllegalArgumentException("quota must be positive");
            }
        }

        public static LlmConfig of(String endpoint, String model, String apiKey, long timeoutMs) {
            return new LlmConfig(endpoint, model, apiKey == null ? "" : apiKey,
                    Duration.ofMillis(timeoutMs), 8192, 65536);
        }
    }

    private final LlmConfig config;
    private final AiModel fallback;
    private final HttpClient client;
    private volatile boolean lastCallDegraded;
    private volatile String lastError;

    public LlmAiModelAdapter(LlmConfig config) {
        this(config, new RuleBasedAiModel());
    }

    public LlmAiModelAdapter(LlmConfig config, AiModel fallback) {
        this.config = Objects.requireNonNull(config, "config");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.client = HttpClient.newBuilder().connectTimeout(config.timeout()).build();
    }

    @Override
    public String generate(String prompt) {
        lastCallDegraded = false;
        lastError = null;
        if (prompt == null || prompt.isBlank()) {
            return degrade(prompt, "empty prompt");
        }
        if (prompt.length() > config.maxPromptChars() || prompt.indexOf('\0') >= 0) {
            return degrade(prompt, "prompt quota or illegal character");
        }
        try {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("model", config.model());
            request.put("prompt", prompt);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.endpoint()))
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            JsonCodec.toJson(request), StandardCharsets.UTF_8));
            if (!config.apiKey().isEmpty()) {
                builder.header("Authorization", "Bearer " + config.apiKey());
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return degrade(prompt, "LLM HTTP status " + response.statusCode());
            }
            String body = response.body();
            if (body.length() > config.maxOutputChars()) {
                return degrade(prompt, "LLM output exceeds quota");
            }
            return extractContent(body);
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return degrade(prompt, "LLM call failed: " + e.getClass().getSimpleName());
        }
    }

    private String degrade(String prompt, String reason) {
        lastCallDegraded = true;
        lastError = reason;
        try {
            String fallbackOut = fallback.generate(prompt == null ? "" : prompt);
            if (fallbackOut != null && fallbackOut.contains("\"modelName\"")) {
                return fallbackOut;
            }
        } catch (RuntimeException ignored) {
            // 降级器也无法解析时返回明确错误，绝不产出空草案
        }
        return JsonCodec.toJson(Map.of("error", "AI_LLM_UNAVAILABLE", "reason", reason));
    }

    public boolean lastCallDegraded() {
        return lastCallDegraded;
    }

    public String lastError() {
        return lastError;
    }

    private static String extractContent(String body) {
        Map<String, Object> parsed = JsonCodec.parseObject(body);
        Object direct = parsed.get("content");
        if (direct instanceof String s && !s.isBlank()) {
            return s;
        }
        if (parsed.get("choices") instanceof List<?> choices && !choices.isEmpty()
                && choices.get(0) instanceof Map<?, ?> choice
                && choice.get("message") instanceof Map<?, ?> message
                && message.get("content") instanceof String content
                && !content.isBlank()) {
            return content;
        }
        throw new IllegalArgumentException("LLM response missing content");
    }
}
