package io.github.xiaoyi0424.hyperflow.spi.data;

/**
 * 数据源提供者 SPI：抽象 Outbound 存储，支撑读写分离与多数据源切换。
 */
public interface DataSourceProvider {
    String name();

    <T> T execute(String dataSourceKey, Object operation);
}
