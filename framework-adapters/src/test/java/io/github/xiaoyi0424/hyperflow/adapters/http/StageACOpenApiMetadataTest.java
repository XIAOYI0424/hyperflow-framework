package io.github.xiaoyi0424.hyperflow.adapters.http;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AC：OpenAPI 元数据携带表/主键/唯一/关系/规则，供管理界面元数据驱动。 */
class StageACOpenApiMetadataTest {

    @Test
    void openApiExposesAdminMetadata() {
        ModelDef model = new ModelDef("Order", 1, true, "owner_user_id", 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("tenant_id", FieldType.STRING).required(),
                FieldDef.of("owner_user_id", FieldType.STRING).required(),
                FieldDef.of("code", FieldType.STRING).required().withUnique(),
                FieldDef.of("amount", FieldType.DECIMAL).required()))
                .withFieldRule("amount", new FieldRule(0.01, 1000.0, null, null, null, null))
                .withRelation(RelationDef.oneToMany("items", "Order", "OrderItem", "order_id"));
        Map<String, Object> doc = OpenApiGenerator.generate(List.of(new ModelCompiler().compile(model)));

        @SuppressWarnings("unchecked")
        Map<String, Object> schemas = (Map<String, Object>) ((Map<String, Object>) doc.get("components"))
                .get("schemas");
        @SuppressWarnings("unchecked")
        Map<String, Object> schema = (Map<String, Object>) schemas.get("Order");

        assertEquals("t_order", schema.get("x-table"));
        assertEquals("id", schema.get("x-primaryKey"));
        assertEquals(List.of("code"), schema.get("x-unique"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> relations = (List<Map<String, Object>>) schema.get("x-relations");
        assertEquals(1, relations.size());
        assertEquals("OrderItem", relations.get(0).get("childModel"));
        assertEquals("order_id", relations.get(0).get("childForeignKey"));

        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> code = (Map<String, Object>) props.get("code");
        assertEquals(true, code.get("unique"));
        assertEquals(true, code.get("required"));
        @SuppressWarnings("unchecked")
        Map<String, Object> amount = (Map<String, Object>) props.get("amount");
        @SuppressWarnings("unchecked")
        Map<String, Object> rule = (Map<String, Object>) amount.get("rule");
        assertEquals(0.01, rule.get("min"));
        assertEquals(1000.0, rule.get("max"));
        assertTrue(OpenApiGenerator.toJson(doc).contains("\"x-relations\""));
    }
}
