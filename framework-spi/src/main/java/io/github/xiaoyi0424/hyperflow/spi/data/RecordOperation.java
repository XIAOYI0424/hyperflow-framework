package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.Map;
import java.util.Objects;

/**
 * 存储批量写操作（补齐阶段 AK · 事务语义）：经
 * {@link RecordStorePort#batch(List)} 一次性提交，存储实现保证
 * <b>全部成功或全部不生效</b>——解决业务批量导入中途失败留半截数据的问题。
 */
public record RecordOperation(Type type, String model, String id, Map<String, Object> record) {

    public enum Type { INSERT, UPDATE, DELETE }

    public RecordOperation {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(id, "id");
        record = record == null ? Map.of() : Map.copyOf(record);
        if (type != Type.DELETE && record.isEmpty()) {
            throw new IllegalArgumentException("Record required for " + type + " operation: "
                    + model + "/" + id);
        }
    }

    public static RecordOperation insert(String model, String id, Map<String, Object> record) {
        return new RecordOperation(Type.INSERT, model, id, record);
    }

    public static RecordOperation update(String model, String id, Map<String, Object> record) {
        return new RecordOperation(Type.UPDATE, model, id, record);
    }

    public static RecordOperation delete(String model, String id) {
        return new RecordOperation(Type.DELETE, model, id, null);
    }
}
