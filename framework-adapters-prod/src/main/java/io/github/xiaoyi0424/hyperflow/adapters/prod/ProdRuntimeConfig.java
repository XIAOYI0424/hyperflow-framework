package io.github.xiaoyi0424.hyperflow.adapters.prod;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.List;

/**
 * 补齐阶段 N · 生产运行配置：承载全部 8 端口真实客户端接入参数。
 *
 * @param shardDataSources 分片数据源列表（每个分片一个主库 DataSource）
 * @param useReplicaReads  分片读是否走从库轮询（读写分离开关）
 * @param redisHost        Redis 地址
 * @param redisPort        Redis 端口
 * @param redisTimeoutMs   Redis 连接/命令超时（毫秒）
 * @param nacosBaseUrl     Nacos 配置中心地址
 * @param nacosGroup       Nacos 分组
 * @param nacosTenant      Nacos 租户（可空）
 * @param eventEndpointUrl 事件发布 HTTP 端点
 * @param eventTimeout     事件发布超时
 * @param shenYuBaseUrl    ShenYu Admin 地址
 * @param shenYuToken      ShenYu Admin 令牌
 * @param shenYuUpstream   注册到 ShenYu 的上游（host:port）
 * @param shenYuGrayWeight ShenYu 灰度权重
 */
public record ProdRuntimeConfig(
        List<DataSource> shardDataSources,
        boolean useReplicaReads,
        String redisHost,
        int redisPort,
        int redisTimeoutMs,
        String nacosBaseUrl,
        String nacosGroup,
        String nacosTenant,
        String eventEndpointUrl,
        Duration eventTimeout,
        String shenYuBaseUrl,
        String shenYuToken,
        String shenYuUpstream,
        int shenYuGrayWeight) {

    public ProdRuntimeConfig {
        shardDataSources = shardDataSources == null ? List.of() : List.copyOf(shardDataSources);
        if (shardDataSources.isEmpty()) {
            throw new IllegalArgumentException("At least one shard DataSource is required");
        }
        if (redisHost == null || redisHost.isBlank()) {
            throw new IllegalArgumentException("redisHost is required");
        }
        if (nacosBaseUrl == null || nacosBaseUrl.isBlank()) {
            throw new IllegalArgumentException("nacosBaseUrl is required");
        }
        if (eventEndpointUrl == null || eventEndpointUrl.isBlank()) {
            throw new IllegalArgumentException("eventEndpointUrl is required");
        }
        if (shenYuBaseUrl == null || shenYuBaseUrl.isBlank()) {
            throw new IllegalArgumentException("shenYuBaseUrl is required");
        }
        eventTimeout = eventTimeout == null ? Duration.ofSeconds(3) : eventTimeout;
    }
}
