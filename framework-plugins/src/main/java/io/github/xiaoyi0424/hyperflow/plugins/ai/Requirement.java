package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;

import java.util.List;

/**
 * AI 需求解析后的结构化中间表示：不直接生效，必须经元数据校验与人工 review。
 *
 * @param modelName           模型名（大驼峰，如 Refund）
 * @param fields              字段列表
 * @param tenantScoped        是否多租户隔离
 * @param dataPermField       行级数据权限字段
 * @param expectedQps         预期峰值 QPS，用于稳定性策略建议
 * @param writeRatio          写流量占比（0~1）
 * @param writeAmplification  写放大系数（>=1）
 */
public record Requirement(
        String modelName,
        List<FieldSpec> fields,
        boolean tenantScoped,
        String dataPermField,
        long expectedQps,
        double writeRatio,
        double writeAmplification) {

    public Requirement {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    public record FieldSpec(
            String name,
            FieldType type,
            boolean primaryKey,
            boolean nullable,
            boolean sensitive,
            String label) {
        public FieldSpec {
            if (label == null) {
                label = name;
            }
        }
    }
}
