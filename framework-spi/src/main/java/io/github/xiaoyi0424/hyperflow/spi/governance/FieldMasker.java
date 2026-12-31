package io.github.xiaoyi0424.hyperflow.spi.governance;

import java.util.Map;

/**
 * 出口字段脱敏端口：由数据治理适配器实现（如 DataMaskingPolicy），
 * CrudEngine 在投影出口统一调用，业务与 CRUD 引擎不感知脱敏规则细节。
 */
public interface FieldMasker {
    Map<String, Object> mask(Map<String, Object> record);
}
