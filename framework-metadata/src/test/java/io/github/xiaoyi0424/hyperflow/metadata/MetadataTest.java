package io.github.xiaoyi0424.hyperflow.metadata;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.store.ExecutionPlanStore;
import io.github.xiaoyi0424.hyperflow.metadata.store.InMemoryExecutionPlanStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MetadataTest {

    static ModelDef orderModel(int version) {
        return new ModelDef("Order", version, true, "owner_user_id", 300,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("status", FieldType.STRING).withIndex(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive()));
    }

    @Test
    void compilerProducesVersionedImmutablePlanAndDdl() {
        ExecutionPlan plan = new ModelCompiler().compile(orderModel(3));
        assertEquals("Order", plan.modelName());
        assertEquals(3, plan.version());
        assertEquals("t_order", plan.tableName());
        assertEquals("id", plan.primaryKey());
        assertTrue(plan.ddl().contains("CREATE TABLE t_order"));
        assertTrue(plan.ddl().contains("PRIMARY KEY"));
        assertTrue(plan.ddl().contains("CREATE INDEX idx_t_order_status"));
        assertTrue(plan.ddl().contains("CREATE INDEX idx_t_order_tenant"));
        assertEquals(List.of("id", "tenant_id", "owner_user_id", "amount", "status"),
                plan.visibleFields(false));
        assertEquals(6, plan.visibleFields(true).size());
    }

    @Test
    void validatorRejectsInvalidModels() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModelCompiler().compile(new ModelDef("Bad", 1, false, null, 0,
                        List.of(FieldDef.of("name", FieldType.STRING)))));
        assertThrows(IllegalArgumentException.class,
                () -> new ModelCompiler().compile(new ModelDef("Bad", 1, true, null, 0,
                        List.of(FieldDef.pk("id", FieldType.LONG)))));
        assertThrows(IllegalArgumentException.class, () -> FieldDef.of("1invalid", FieldType.STRING));
    }

    @Test
    void validatorRejectsDuplicateFieldsAndMissingDataPermField() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModelCompiler().compile(new ModelDef("Dup", 1, false, null, 0,
                        List.of(FieldDef.pk("id", FieldType.LONG), FieldDef.of("id", FieldType.STRING)))));
        assertThrows(IllegalArgumentException.class,
                () -> new ModelCompiler().compile(new ModelDef("BadPerm", 1, false, "missing_col", 0,
                        List.of(FieldDef.pk("id", FieldType.LONG)))));
        assertThrows(IllegalArgumentException.class, () -> new ModelDef("bad", 1, false, null, 0, List.of()));
    }

    @Test
    void storeIgnoresOlderVersion() {
        ExecutionPlanStore store = new InMemoryExecutionPlanStore();
        store.put(new ModelCompiler().compile(orderModel(5)));
        store.refresh("Order", name -> new ModelCompiler().compile(orderModel(2)));
        assertEquals(5, store.latest("Order").orElseThrow().version(), "拒绝旧版本覆盖");
    }

    @Test
    void storeIsFailStaticWhenRemoteFails() {
        ExecutionPlanStore store = new InMemoryExecutionPlanStore();
        ExecutionPlan v1 = new ModelCompiler().compile(orderModel(1));
        store.put(v1);
        assertFalse(store.refresh("Order", name -> { throw new IllegalStateException("metadata service down"); }));
        assertEquals(1, store.latest("Order").orElseThrow().version(), "沿用本地已验证版本");

        assertTrue(store.refresh("Order", name -> new ModelCompiler().compile(orderModel(2))));
        assertEquals(2, store.latest("Order").orElseThrow().version());
    }
}
