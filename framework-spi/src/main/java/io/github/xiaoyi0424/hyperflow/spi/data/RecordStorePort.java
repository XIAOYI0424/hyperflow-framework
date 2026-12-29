package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 通用记录存储端口：自动 CRUD 引擎通过此端口访问数据，不感知具体数据库。
 * Outbound 适配器（内存 / JDBC / 分库分表）实现此契约。
 */
public interface RecordStorePort {
    void insert(String model, String id, Map<String, Object> record);

    Optional<Map<String, Object>> findById(String model, String id);

    List<Map<String, Object>> findAll(String model);

    void update(String model, String id, Map<String, Object> record);

    void delete(String model, String id);
}
