package io.github.xiaoyi0424.hyperflow.plugins.mcp.tools;

import java.util.LinkedHashMap;
import java.util.Map;

/** 构建 MCP tools/list 的 JSON Schema 输入契约。 */
final class McpSchemas {

    private McpSchemas() {
    }

    static Map<String, Object> object(Property... properties) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (Property p : properties) {
            props.put(p.name, p.schema);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "object");
        out.put("properties", props);
        return out;
    }

    static Property string(String name, boolean required) {
        return new Property(name, Map.of("type", "string"), required);
    }

    static Property number(String name, boolean required) {
        return new Property(name, Map.of("type", "number"), required);
    }

    static Property bool(String name, boolean required) {
        return new Property(name, Map.of("type", "boolean"), required);
    }

    record Property(String name, Map<String, Object> schema, boolean required) {
    }
}
