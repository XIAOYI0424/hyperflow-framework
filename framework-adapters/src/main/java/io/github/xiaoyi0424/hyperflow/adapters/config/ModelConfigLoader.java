package io.github.xiaoyi0424.hyperflow.adapters.config;

import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.RelationDef;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 声明式模型配置加载器：把 JSON 配置解析为 {@link ModelDef} 列表，
 * 让业务开发者无需编写 Java 元数据代码即可声明模型与字段校验规则。
 *
 * <pre>
 * {
 *   "models": [
 *     {
 *       "name": "Product", "version": 1, "tenantScoped": true,
 *       "dataPermField": "owner_user_id", "cacheTtlSec": 30,
 *       "fields": [
 *         {"name": "id", "type": "LONG", "primaryKey": true},
 *         {"name": "tenant_id", "type": "STRING", "required": true},
 *         {"name": "owner_user_id", "type": "STRING", "required": true},
 *         {"name": "name", "type": "STRING", "required": true},
 *         {"name": "price", "type": "DECIMAL", "required": true},
 *         {"name": "status", "type": "STRING"}
 *       ],
 *       "rules": [
 *         {"field": "price", "min": 0.01, "max": 100000},
 *         {"field": "status", "enum": ["PENDING", "PAID"]},
 *         {"field": "name", "minLength": 1, "maxLength": 64, "pattern": "^[a-zA-Z0-9 _-]+$"}
 *       ]
 *     }
 *   ]
 * }
 * </pre>
 */
public final class ModelConfigLoader {

    private ModelConfigLoader() {
    }

    public static List<ModelDef> load(Path file) throws IOException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static List<ModelDef> parse(String json) {
        Object parsed = JsonCodec.parse(json);
        List<?> rawModels;
        if (parsed instanceof List<?> list) {
            rawModels = list;
        } else if (parsed instanceof Map<?, ?> map) {
            Object models = map.get("models");
            if (models instanceof List<?> list) {
                rawModels = list;
            } else if (map.containsKey("fields")) {
                rawModels = List.of(map);
            } else {
                throw new IllegalArgumentException(
                        "Model config must contain 'models' array or a single model object with 'fields'");
            }
        } else {
            throw new IllegalArgumentException("Model config must be a JSON object or array");
        }
        List<ModelDef> result = new ArrayList<>();
        for (Object raw : rawModels) {
            result.add(parseModel(asMap(raw, "model")));
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Model config contains no models");
        }
        return List.copyOf(result);
    }

    private static ModelDef parseModel(Map<String, Object> map) {
        String name = requiredString(map, "name");
        int version = intValue(map.get("version"), 1);
        boolean tenantScoped = boolValue(map.get("tenantScoped"), false);
        String dataPermField = stringValue(map.get("dataPermField"));
        long cacheTtlSec = longValue(map.get("cacheTtlSec"), 0L);

        Object rawFields = map.get("fields");
        if (!(rawFields instanceof List<?> fieldList) || fieldList.isEmpty()) {
            throw new IllegalArgumentException("Model fields must be a non-empty array: " + name);
        }
        List<FieldDef> fields = new ArrayList<>();
        for (Object rawField : fieldList) {
            fields.add(parseField(asMap(rawField, "field")));
        }
        Map<String, FieldRule> rules = parseRules(map.get("rules"));
        List<RelationDef> relations = parseRelations(name, map.get("relations"));
        return new ModelDef(name, version, tenantScoped, dataPermField, cacheTtlSec,
                fields, rules, relations);
    }

    private static List<RelationDef> parseRelations(String parentModel, Object rawRelations) {
        if (rawRelations == null) {
            return List.of();
        }
        if (!(rawRelations instanceof List<?> list)) {
            throw new IllegalArgumentException("Model relations must be a JSON array: " + parentModel);
        }
        List<RelationDef> out = new ArrayList<>();
        for (Object raw : list) {
            Map<String, Object> map = asMap(raw, "relation");
            out.add(new RelationDef(
                    requiredString(map, "name"),
                    parentModel,
                    requiredString(map, "childModel"),
                    requiredString(map, "childForeignKey"),
                    stringValue(map.get("parentKey"))));
        }
        return out;
    }

    private static FieldDef parseField(Map<String, Object> map) {
        String name = requiredString(map, "name");
        String typeText = requiredString(map, "type");
        FieldType type;
        try {
            type = FieldType.valueOf(typeText.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown field type '" + typeText + "' for field " + name
                    + " (expected LONG/STRING/DECIMAL/BOOLEAN/DATETIME)");
        }
        boolean primaryKey = boolValue(map.get("primaryKey"), boolValue(map.get("pk"), false));
        boolean required = boolValue(map.get("required"), false);
        boolean nullable;
        if (map.containsKey("nullable")) {
            nullable = boolValue(map.get("nullable"), true);
        } else if (primaryKey) {
            nullable = false;
        } else {
            nullable = !required;
        }
        boolean indexed = boolValue(map.get("indexed"), boolValue(map.get("index"), false));
        boolean unique = map.containsKey("unique") ? boolValue(map.get("unique"), false) : primaryKey;
        boolean sensitive = boolValue(map.get("sensitive"), false);
        String label = stringValue(map.get("label"));
        return new FieldDef(name, type, primaryKey, nullable, indexed, unique, sensitive,
                label == null ? name : label);
    }

    private static Map<String, FieldRule> parseRules(Object rawRules) {
        if (rawRules == null) {
            return Map.of();
        }
        if (!(rawRules instanceof List<?> ruleList)) {
            throw new IllegalArgumentException("Model rules must be a JSON array");
        }
        Map<String, FieldRule> rules = new LinkedHashMap<>();
        for (Object rawRule : ruleList) {
            Map<String, Object> ruleMap = asMap(rawRule, "rule");
            String field = requiredString(ruleMap, "field");
            if (rules.containsKey(field)) {
                throw new IllegalArgumentException("Duplicate field rule for: " + field);
            }
            Set<String> enumValues = stringSet(ruleMap.get("enum"));
            FieldRule rule = new FieldRule(
                    doubleValue(ruleMap.get("min")),
                    doubleValue(ruleMap.get("max")),
                    enumValues,
                    stringValue(ruleMap.get("pattern")),
                    nullableInt(ruleMap.get("minLength")),
                    nullableInt(ruleMap.get("maxLength")));
            rules.put(field, rule);
        }
        return rules;
    }

    private static Map<String, Object> asMap(Object raw, String what) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object for " + what);
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static String requiredString(Map<String, Object> map, String key) {
        String value = stringValue(map.get(key));
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required config field: " + key);
        }
        return value;
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean boolValue(Object value, boolean defaultValue) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return "true".equalsIgnoreCase(text.trim());
        }
        return defaultValue;
    }

    private static int intValue(Object value, int defaultValue) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Integer.parseInt(text.trim());
        }
        return defaultValue;
    }

    private static long longValue(Object value, long defaultValue) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Long.parseLong(text.trim());
        }
        return defaultValue;
    }

    private static Integer nullableInt(Object value) {
        if (value == null) {
            return null;
        }
        return intValue(value, 0);
    }

    private static Double doubleValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Double.parseDouble(text.trim());
        }
        throw new IllegalArgumentException("Expected numeric config value but got: " + value);
    }

    private static Set<String> stringSet(Object value) {
        if (value == null) {
            return Set.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Field rule 'enum' must be a JSON array");
        }
        Set<String> out = new TreeSet<>();
        for (Object item : list) {
            if (item == null) {
                throw new IllegalArgumentException("Field rule 'enum' must not contain null");
            }
            out.add(String.valueOf(item));
        }
        return out;
    }
}
