package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.*;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AB：非主键唯一约束运行时校验 + 一对多关系查询。 */
class CrudUniqueAndRelationTest {

    private static PermissionProvider allowAll() {
        return new PermissionProvider() {
            @Override
            public String name() {
                return "allow-all";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                return "all";
            }
        };
    }

    private static BizContext ctx() {
        return new BizContext("t1", "alice", "", null, Map.of());
    }

    private static ExecutionPlan userPlan() {
        return new ModelCompiler().compile(new ModelDef("User", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("email", FieldType.STRING).required().withUnique(),
                FieldDef.of("name", FieldType.STRING).required())));
    }

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("owner_user_id", FieldType.STRING).required()))
                .withRelation(RelationDef.oneToMany("items", "Order", "OrderItem", "order_id")));
    }

    private static ExecutionPlan itemPlan() {
        return new ModelCompiler().compile(new ModelDef("OrderItem", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("order_id", FieldType.LONG).required(),
                FieldDef.of("sku", FieldType.STRING).required())));
    }

    @Test
    void nonPrimaryKeyUniqueConstraintIsEnforcedAtRuntime() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allowAll());
        ExecutionPlan plan = userPlan();
        engine.create(plan, Map.of("id", 1L, "email", "a@example.com", "name", "Alice"), ctx());
        engine.create(plan, Map.of("id", 2L, "email", "b@example.com", "name", "Bob"), ctx());

        IllegalArgumentException dup = assertThrows(IllegalArgumentException.class,
                () -> engine.create(plan, Map.of("id", 3L, "email", "a@example.com", "name", "Eve"), ctx()));
        assertTrue(dup.getMessage().contains("Duplicate unique field: email"));

        // 主键不同但唯一字段不同，正常成功
        engine.create(plan, Map.of("id", 3L, "email", "c@example.com", "name", "Carol"), ctx());
        assertEquals(3, engine.list(plan, ctx()).size());
    }

    @Test
    void oneToManyRelationReturnsOnlyMatchingChildren() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allowAll());
        ExecutionPlan orders = orderPlan();
        ExecutionPlan items = itemPlan();
        RelationDef relation = orders.relation("items").orElseThrow();

        engine.create(orders, Map.of("id", 1L, "owner_user_id", "alice"), ctx());
        engine.create(orders, Map.of("id", 2L, "owner_user_id", "alice"), ctx());
        engine.create(items, Map.of("id", 10L, "order_id", 1L, "sku", "sku-A"), ctx());
        engine.create(items, Map.of("id", 11L, "order_id", 1L, "sku", "sku-B"), ctx());
        engine.create(items, Map.of("id", 12L, "order_id", 2L, "sku", "sku-C"), ctx());

        List<Map<String, Object>> children = engine.findChildren(orders, items, relation, 1L, ctx());
        assertEquals(2, children.size());
        assertTrue(children.stream().allMatch(c -> Integer.valueOf(1).equals(c.get("order_id"))
                || Long.valueOf(1L).equals(c.get("order_id"))));
        assertEquals(1, engine.findChildren(orders, items, relation, 2L, ctx()).size());
        assertThrows(IllegalArgumentException.class,
                () -> engine.findChildren(orders, items, relation, 99L, ctx()));
    }
}
