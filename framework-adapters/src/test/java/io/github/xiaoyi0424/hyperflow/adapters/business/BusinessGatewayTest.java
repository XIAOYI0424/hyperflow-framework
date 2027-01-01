package io.github.xiaoyi0424.hyperflow.adapters.business;

import io.github.xiaoyi0424.hyperflow.action.crud.CrudEngine;
import io.github.xiaoyi0424.hyperflow.adapters.store.AttributePermissionProvider;
import io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 AF 验收：BusinessGateway 业务网关——受治理条件查询与声明式规则校验
 * 的统一入口，租户/行级/列级权限强制生效。
 */
class BusinessGatewayTest {

    private static ModelDef questionModel() {
        return new ModelDef("Question", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("status", FieldType.STRING).required(),
                        FieldDef.of("stem", FieldType.STRING).required(),
                        FieldDef.of("answer", FieldType.STRING).required().withSensitive()))
                .withFieldRule("status",
                        new FieldRule(null, null, Set.of("ACTIVE", "DISABLED"), null, null, null));
    }

    private static BusinessGateway gateway(InMemoryRecordStore store) {
        InMemoryExecutionPlanStore plans = new InMemoryExecutionPlanStore();
        plans.put(new ModelCompiler().compile(questionModel()));
        return new BusinessGateway(plans, new CrudEngine(store, new AttributePermissionProvider()));
    }

    private static BizContext ctx(String tenant, String user, String perm) {
        return new BizContext(tenant, user, "tr", "rq", Map.of("hf.dataPerm", perm, "hf.columnPerm", "base"));
    }

    @Test
    void gatewayQueryPushdownFilterOrderAndHideSensitive() {
        InMemoryRecordStore store = new InMemoryRecordStore();
        BusinessGateway gateway = gateway(store);
        BizContext owner = ctx("t1", "u1", "all");
        store.insert("t_question", "1", Map.of("id", 1L, "tenant_id", "t1", "owner_user_id", "u1",
                "status", "ACTIVE", "stem", "2+2=?", "answer", "4"));
        store.insert("t_question", "2", Map.of("id", 2L, "tenant_id", "t1", "owner_user_id", "u1",
                "status", "DISABLED", "stem", "1+1=?", "answer", "2"));
        store.insert("t_question", "3", Map.of("id", 3L, "tenant_id", "t2", "owner_user_id", "u9",
                "status", "ACTIVE", "stem", "x", "answer", "y"));

        RecordQueryResult active = gateway.query("Question",
                RecordQuery.none().withFilter("status", "ACTIVE"), owner);
        assertEquals(1, active.total());
        assertEquals("2+2=?", active.items().get(0).get("stem"));
        assertFalse(active.items().get(0).containsKey("answer"), "sensitive 字段被列级权限隐藏");

        RecordQueryResult self = gateway.query("Question", RecordQuery.none(), ctx("t1", "u1", "self"));
        assertEquals(2, self.total(), "self 权限只看到自己出的题");

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> gateway.list("Missing", owner));
        assertTrue(unknown.getMessage().contains("Unknown model"));
    }

    @Test
    void gatewayValidateEnforcesDeclaredRulesAndRequiredFields() {
        BusinessGateway gateway = gateway(new InMemoryRecordStore());
        BizContext ctx = ctx("t1", "u1", "all");

        gateway.validate("Question", Map.of("id", 1L, "tenant_id", "t1", "owner_user_id", "u1",
                "status", "ACTIVE", "stem", "合法题干", "answer", "A"));
        IllegalArgumentException rule = assertThrows(IllegalArgumentException.class,
                () -> gateway.validate("Question", Map.of("id", 2L, "tenant_id", "t1",
                        "owner_user_id", "u1", "status", "GHOST", "stem", "题干", "answer", "A")));
        assertTrue(rule.getMessage().contains("status"), "枚举规则经声明式 rules 校验生效");
        IllegalArgumentException required = assertThrows(IllegalArgumentException.class,
                () -> gateway.validate("Question", Map.of("id", 3L, "tenant_id", "t1",
                        "owner_user_id", "u1", "status", "ACTIVE", "answer", "A")));
        assertTrue(required.getMessage().contains("stem"));
    }
}
