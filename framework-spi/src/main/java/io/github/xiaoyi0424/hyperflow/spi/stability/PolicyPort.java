package io.github.xiaoyi0424.hyperflow.spi.stability;

import java.util.Map;
import java.util.Optional;

/**
 * 稳定性策略读写端口：MCP 策略工具通过此 SPI 访问外部化配置，
 * 不直接依赖 StabilityPolicyRepository 具体实现。
 */
public interface PolicyPort {
    Optional<String> get(String action, String key);

    void set(String action, String key, String value);

    Map<String, String> snapshot(String action);
}
