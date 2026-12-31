package io.github.xiaoyi0424.hyperflow.adapters.prod.mq;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.outbox.OutboxMessage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 补齐阶段 M · HTTP 事件发布适配器：把 OutboxRelay 的可靠投递对接到 HTTP 端点
 * （RocketMQ/Kafka Connector、Webhook 或自建事件网关均为 HTTP 收口），
 * 重试退避与死信由 {@code OutboxRelay} 统一负责（阶段 2 机制）。
 *
 * <p>非 2xx 或超时视为投递失败 → Outbox 保留待投，恢复后自动补投。
 */
public final class HttpEventPublisher implements Consumer<OutboxMessage>, AutoCloseable {
    private final HttpClient client;
    private final String endpointUrl;
    private final Duration timeout;

    public HttpEventPublisher(String endpointUrl, Duration timeout) {
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        this.endpointUrl = endpointUrl;
        this.timeout = timeout == null ? Duration.ofSeconds(3) : timeout;
    }

    /** 健康探针：对事件端点做 GET，2xx 视为可用。 */
    public boolean ping() {
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(endpointUrl))
                    .timeout(Duration.ofSeconds(3))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    @Override
    public void accept(OutboxMessage message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", message.id());
        body.put("topic", message.topic());
        body.put("eventType", message.eventType());
        body.put("payload", message.payload());
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpointUrl))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Event-Id", message.id())
                .header("X-Event-Type", message.eventType())
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(body), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("Event endpoint returned " + response.statusCode()
                        + " for " + message.id());
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Event publish failed: " + message.id(), e);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
