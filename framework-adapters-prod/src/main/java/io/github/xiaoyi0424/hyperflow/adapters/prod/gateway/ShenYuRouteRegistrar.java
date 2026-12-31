package io.github.xiaoyi0424.hyperflow.adapters.prod.gateway;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 补齐阶段 M · ShenYu 网关注册适配器（纯 JDK HTTP）：把本地路由表
 * （路径 → 上游 + 灰度权重）注册/同步到 ShenYu Admin，支持一键全量同步与探针。
 */
public final class ShenYuRouteRegistrar implements AutoCloseable {
    private final HttpClient client;
    private final String adminBaseUrl;
    private final String token;

    public ShenYuRouteRegistrar(String adminBaseUrl, String token) {
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        this.adminBaseUrl = adminBaseUrl.endsWith("/")
                ? adminBaseUrl.substring(0, adminBaseUrl.length() - 1) : adminBaseUrl;
        this.token = token;
    }

    /** 健康探针：Admin 可达即视为可用。 */
    public boolean ping() {
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(adminBaseUrl))
                    .timeout(Duration.ofSeconds(3))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode() >= 200 && response.statusCode() < 500;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    /** 注册/同步一条路由：POST 路径、上游与灰度权重到 ShenYu Admin。 */
    public Map<String, Object> registerRoute(String path, String upstream, int grayWeight) {
        Map<String, Object> routeMeta = new LinkedHashMap<>();
        routeMeta.put("uri", path);
        routeMeta.put("upstream", upstream);
        routeMeta.put("grayWeight", grayWeight);
        routeMeta.put("source", "hyperflow");
        HttpRequest request = HttpRequest.newBuilder(URI.create(adminBaseUrl + "/soul-admin/route/register"))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Admin-Token", token == null ? "" : token)
                .timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(JsonCodec.write(routeMeta), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("ShenYu route register failed: " + response.statusCode());
            }
            Map<String, Object> out = new LinkedHashMap<>(routeMeta);
            out.put("registered", true);
            return out;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("ShenYu admin unreachable: " + adminBaseUrl, e);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
