package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.governance.FieldMasker;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 J：CrudEngine/PageResult 在 action 模块内的自测（覆盖率门禁校准）。 */
class CrudEngineTest {

    /** action 模块内自用的内存存储测试替身（不依赖 adapters）。 */
    static final class MapRecordStore implements RecordStorePort {
        private final Map<String, Map<String, Map<String, Object>>> tables = new ConcurrentHashMap<>();

        @Override
        public void insert(String model, String id, Map<String, Object> record) {
            Map<String, Map<String, Object>> table =
                    tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
            if (table.putIfAbsent(id, Map.copyOf(record)) != null) {
                throw new IllegalArgumentException("Duplicate id: " + id + " in " + model);
            }
        }

        @Override
        public Optional<Map<String, Object>> findById(String model, String id) {
            Map<String, Map<String, Object>> table = tables.getOrDefault(model, Map.of());
            Map<String, Object> record = table.get(id);
            return record == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(record));
        }

        @Override
        public List<Map<String, Object>> findAll(String model) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> record : tables.getOrDefault(model, Map.of()).values()) {
                out.add(new LinkedHashMap<>(record));
            }
            return List.copyOf(out);
        }

        @Override
        public void update(String model, String id, Map<String, Object> record) {
            Map<String, Map<String, Object>> table =
                    tables.computeIfAbsent(model, k -> new ConcurrentHashMap<>());
            if (!table.containsKey(id)) {
                throw new IllegalArgumentException("Not found: " + id);
            }
            table.put(id, Map.copyOf(record));
        }

        @Override
        public void delete(String model, String id) {
            Map<String, Map<String, Object>> table = tables.getOrDefault(model, Map.of());
            table.remove(id);
        }
    }

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("internal_note", FieldType.STRING).withSensitive())));
    }

    @Test
    void crudLifecycleWithMaskingPaginationAndRowPermission() {
        ExecutionPlan plan = orderPlan();
        PermissionProvider permission = new PermissionProvider() {
            @Override
            public String name() {
                return "test-permission";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                if (modelName.endsWith(".columns")) {
                    return context.attributes().getOrDefault("hf.columnPerm", "tenant");
                }
                return context.attributes().getOrDefault("hf.dataPerm", "tenant");
            }
        };
        FieldMasker masker = record -> {
            Map<String, Object> out = new LinkedHashMap<>(record);
            if (out.containsKey("internal_note")) {
                out.put("internal_note", "******");
            }
            return out;
        };
        CrudEngine engine = new CrudEngine(new MapRecordStore(), permission, masker);
        BizContext alice = new BizContext("t1", "alice", "tr", "rq",
                Map.of("hf.dataPerm", "self", "hf.columnPerm", "all"));

        engine.create(plan, Map.of("id", 1L, "owner_user_id", "alice",
                "amount", 10, "internal_note", "secret"), alice);
        BizContext bob = new BizContext("t1", "bob", "tr", "rq2", Map.of("hf.dataPerm", "self"));
        engine.create(plan, Map.of("id", 2L, "owner_user_id", "bob",
                "amount", 20, "internal_note", "s2"), bob);

        assertEquals("******", engine.findById(plan, 1L, alice).orElseThrow().get("internal_note"),
                "FieldMasker 出口统一脱敏");
        assertEquals(1, engine.list(plan, alice).size(), "self 数据权限行级过滤");

        PageResult page = engine.page(plan, alice, 1, 1);
        assertEquals(1, page.total());
        assertEquals(1, page.records().size());
        assertEquals(1, page.totalPages());
        assertTrue(engine.page(plan, alice, 2, 1).records().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> engine.page(plan, alice, 0, 1));

        assertEquals(1, engine.list(plan, bob).size(), "bob 只能看到自己的记录");
        assertTrue(engine.findById(plan, 1L, bob).isEmpty());
    }

    @Test
    void validationRejectsMissingUnknownAndTypedFields() {
        ExecutionPlan plan = orderPlan();
        CrudEngine engine = new CrudEngine(new MapRecordStore(), new PermissionProvider() {
            @Override
            public String name() {
                return "all-permission";
            }

            @Override
            public String dataPermissionExpression(String modelName, BizContext context) {
                return "all";
            }
        }, null);
        BizContext ctx = BizContext.of("t1", "alice", "tr", "rq");

        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice"), ctx), "缺 amount 必填字段");
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "amount", 1, "ghost", "x"), ctx), "未知字段");
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 3L, "owner_user_id", "alice", "amount", "not-number"), ctx), "类型不匹配");
        assertThrows(IllegalArgumentException.class, () -> engine.delete(plan, 999, ctx));
    }

    @Test
    void pageResultComputesTotalPagesAndIsImmutable() {
        PageResult page = new PageResult(List.of(Map.of("id", 1L)), 5, 1, 2);
        assertEquals(1, page.records().size());
        assertEquals(5, page.total());
        assertEquals(3, page.totalPages());
        assertThrows(UnsupportedOperationException.class, () -> page.records().add(Map.of()));
    }
}
