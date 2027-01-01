package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AF 验收：CrudEngine 受治理条件查询（过滤/排序/分页，权限过滤先行），
 * 以及可空字段显式 null 视为缺省、PayloadValidator 独立复用声明式规则。
 */
class CrudEngineQueryTest {

    private static ExecutionPlan plan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("note", FieldType.STRING))));
    }

    private static PermissionProvider allPermission() {
        return new PermissionProvider() {
            @Override
            public String name() {
                return "all-permission";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                return "all";
            }
        };
    }

    @Test
    void conditionalQueryFiltersSortsPagesAndIsolatesTenants() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allPermission());
        ExecutionPlan plan = plan();
        BizContext t1 = BizContext.of("t1", "u1", "tr", "rq");
        BizContext t2 = BizContext.of("t2", "u2", "tr", "rq");
        engine.create(plan, Map.of("id", 1L, "owner_user_id", "u1", "amount", 30, "note", "a"), t1);
        engine.create(plan, Map.of("id", 2L, "owner_user_id", "u1", "amount", 10, "note", "b"), t1);
        engine.create(plan, Map.of("id", 3L, "owner_user_id", "u1", "amount", 20, "note", "a"), t1);
        engine.create(plan, Map.of("id", 4L, "owner_user_id", "u2", "amount", 99, "note", "a"), t2);

        RecordQueryResult result = engine.query(plan,
                RecordQuery.none().withFilter("note", "a").withOrder(RecordQuery.Order.desc("amount")), t1);
        assertEquals(2, result.total(), "total 为租户隔离与条件过滤后的总数");
        assertEquals(List.of(1L, 3L), result.items().stream()
                        .map(r -> ((Number) r.get("id")).longValue()).toList(),
                "amount 降序排序");

        RecordQueryResult page = engine.query(plan, RecordQuery.none().page(2, 2), t1);
        assertEquals(3, page.total());
        assertEquals(1, page.items().size(), "第 2 页只剩 1 条");

        assertEquals(1, engine.query(plan, RecordQuery.none(), t2).total(), "另一租户只见自己的记录");
    }

    @Test
    void explicitNullOnNullableFieldIsTreatedAsAbsent() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allPermission());
        ExecutionPlan plan = plan();
        BizContext ctx = BizContext.of("t1", "u1", "tr", "rq");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", 1L);
        payload.put("owner_user_id", "u1");
        payload.put("amount", 5);
        payload.put("note", null);
        Map<String, Object> created = engine.create(plan, payload, ctx);
        assertFalse(created.containsKey("note"), "可空字段显式 null 视为缺省，不再写入");

        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("id", 2L);
        bad.put("owner_user_id", "u1");
        bad.put("amount", null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> engine.create(plan, bad, ctx), "非空字段显式 null 给出明确报错");
        assertTrue(e.getMessage().contains("amount"));
    }

    @Test
    void sensitiveFieldFilterRequiresColumnPermission() {
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Secret", 1, false, null, 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("answer", FieldType.STRING).withSensitive())));
        PermissionProvider columnsTenant = new PermissionProvider() {
            @Override
            public String name() {
                return "data-all-columns-tenant";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                return modelName.endsWith(".columns") ? "tenant" : "all";
            }
        };
        BizContext ctx = BizContext.of("t1", "u1", "tr", "rq");
        CrudEngine guarded = new CrudEngine(new CrudEngineTest.MapRecordStore(), columnsTenant);
        guarded.create(plan, Map.of("id", 1L, "answer", "B"), ctx);
        IllegalArgumentException probe = assertThrows(IllegalArgumentException.class,
                () -> guarded.query(plan, RecordQuery.none().withFilter("answer", "B"), ctx),
                "无列级 all 权限时拒绝按敏感字段探测式过滤");
        assertTrue(probe.getMessage().contains("answer"));
        assertEquals(1, guarded.query(plan, RecordQuery.none(), ctx).total(), "无过滤条件不受影响");

        CrudEngine open = new CrudEngine(new CrudEngineTest.MapRecordStore(), allPermission());
        open.create(plan, Map.of("id", 1L, "answer", "B"), ctx);
        assertEquals(1, open.query(plan, RecordQuery.none().withFilter("answer", "B"), ctx).total(),
                "列级 all 权限可按敏感字段过滤");
    }

    @Test
    void payloadValidatorEnforcesDeclaredRulesWithoutWriting() {
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Item", 1, false, null, 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("status", FieldType.STRING).required()))
                .withFieldRule("status",
                        new FieldRule(null, null, Set.of("ACTIVE", "DISABLED"), null, null, null)));

        PayloadValidator.validate(plan, Map.of("id", 1L, "status", "ACTIVE"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> PayloadValidator.validate(plan, Map.of("id", 2L, "status", "GHOST")));
        assertTrue(e.getMessage().contains("status"));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> PayloadValidator.validate(plan, Map.of("id", 3L, "status", "ACTIVE", "ghost", "x")));
        assertTrue(unknown.getMessage().contains("ghost"));
    }
}
