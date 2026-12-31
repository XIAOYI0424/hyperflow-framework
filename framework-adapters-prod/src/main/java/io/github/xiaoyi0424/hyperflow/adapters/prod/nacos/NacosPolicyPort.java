package io.github.xiaoyi0424.hyperflow.adapters.prod.nacos;

import io.github.xiaoyi0424.hyperflow.spi.stability.PolicyPort;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * 补齐阶段 M · Nacos 配置中心适配器（{@link PolicyPort} SPI 的真实 HTTP OpenAPI 实现，纯 JDK）：
 * 稳定性策略以 properties 形式存储于 Nacos（dataId = stability/&lt;action&gt;.properties），
 * 支持拉取、发布与热更新（Push 后下次读取即时生效），故障 fail-closed。
 */
public final class NacosPolicyPort implements PolicyPort, AutoCloseable {
    private final HttpClient client;
    private final String baseUrl;
    private final String group;
    private final String tenant;

    public NacosPolicyPort(String baseUrl, String group, String tenant) {
        this.client = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.group = group;
        this.tenant = tenant;
    }

    /** 健康探针：能访问 Nacos 配置端点（200/404 均视为服务可达）即视为可用。 */
    public boolean ping() {
        try {
            fetchRaw("probe");
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String dataId(String action) {
        return "stability/" + action + ".properties";
    }

    private String fetchRaw(String action) {
        String url = baseUrl + "/nacos/v1/cs/configs?dataId="
                + java.net.URLEncoder.encode(dataId(action), StandardCharsets.UTF_8)
                + "&group=" + java.net.URLEncoder.encode(group, StandardCharsets.UTF_8)
                + (tenant == null || tenant.isBlank() ? "" : "&tenant=" + java.net.URLEncoder.encode(tenant, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(3))
                .GET().build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return "";
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Nacos getConfig failed: " + response.statusCode());
            }
            return response.body();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Nacos unreachable: " + baseUrl, e);
        }
    }

    private void publishRaw(String action, String content) {
        String form = "dataId=" + java.net.URLEncoder.encode(dataId(action), StandardCharsets.UTF_8)
                + "&group=" + java.net.URLEncoder.encode(group, StandardCharsets.UTF_8)
                + (tenant == null || tenant.isBlank() ? "" : "&tenant=" + java.net.URLEncoder.encode(tenant, StandardCharsets.UTF_8))
                + "&content=" + java.net.URLEncoder.encode(content, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/nacos/v1/cs/configs"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Nacos publishConfig failed: " + response.statusCode());
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Nacos unreachable: " + baseUrl, e);
        }
    }

    private Properties loadProperties(String action) {
        Properties props = new Properties();
        try {
            props.load(new java.io.StringReader(fetchRaw(action)));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to parse Nacos config content", e);
        }
        return props;
    }

    @Override
    public Optional<String> get(String action, String key) {
        return Optional.ofNullable(loadProperties(action).getProperty(key));
    }

    @Override
    public void set(String action, String key, String value) {
        Properties props = loadProperties(action);
        props.setProperty(key, value);
        StringBuilder content = new StringBuilder();
        for (String name : props.stringPropertyNames()) {
            content.append(name).append('=').append(props.getProperty(name)).append('\n');
        }
        publishRaw(action, content.toString());
    }

    @Override
    public Map<String, String> snapshot(String action) {
        Map<String, String> out = new LinkedHashMap<>();
        Properties props = loadProperties(action);
        for (String name : props.stringPropertyNames()) {
            out.put(name, props.getProperty(name));
        }
        return out;
    }

    @Override
    public void close() {
        client.close();
    }
}
