package io.github.xiaoyi0424.hyperflow.plugins.ai;

import io.github.xiaoyi0424.hyperflow.plugins.mcp.JsonCodec;
import io.github.xiaoyi0424.hyperflow.spi.ai.AiModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 离线确定性 AiModel 实现：支持 JSON 需求或结构化文本需求，零外部依赖。
 * 生产接入真实 LLM 时实现同一 AiModel SPI 替换即可，后续校验与人工 review 不变。
 *
 * <p>文本格式示例：
 * <pre>
 * model: Refund
 * tenantScoped: true
 * dataPermField: owner_user_id
 * expectedQps: 500
 * fields: id:LONG:pk, owner_user_id:STRING:required, amount:DECIMAL:required, internal_note:STRING:sensitive
 * </pre>
 */
public final class RuleBasedAiModel implements AiModel {

    @Override
    public String generate(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Empty requirement prompt");
        }
        String trimmed = prompt.trim();
        if (trimmed.startsWith("{")) {
            return JsonCodec.toJson(JsonCodec.parseObject(trimmed));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> fields = new ArrayList<>();
        for (String line : trimmed.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            switch (key) {
                case "model", "modelname" -> out.put("modelName", value);
                case "tenantscoped" -> out.put("tenantScoped", Boolean.parseBoolean(value));
                case "datapermfield" -> out.put("dataPermField", value);
                case "expectedqps" -> out.put("expectedQps", Long.parseLong(value));
                case "writeratio" -> out.put("writeRatio", Double.parseDouble(value));
                case "writeamplification" -> out.put("writeAmplification", Double.parseDouble(value));
                case "fields" -> {
                    for (String spec : value.split(",")) {
                        fields.add(parseField(spec.trim()));
                    }
                }
                default -> {
                    // 忽略未知说明行，仅消费结构化契约字段
                }
            }
        }
        out.put("fields", fields);
        return JsonCodec.toJson(out);
    }

    private static Map<String, Object> parseField(String spec) {
        String[] parts = spec.split(":");
        if (parts.length < 2) {
            throw new IllegalArgumentException("Invalid field spec: " + spec);
        }
        String flags = parts.length > 2 ? parts[2].toLowerCase(Locale.ROOT) : "";
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", parts[0].trim());
        field.put("type", parts[1].trim().toUpperCase(Locale.ROOT));
        field.put("primaryKey", flags.contains("pk"));
        field.put("nullable", flags.contains("nullable") || flags.contains("pk"));
        field.put("sensitive", flags.contains("sensitive"));
        return field;
    }
}
