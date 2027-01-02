package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueries;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AN：查询字段白名单守卫 + 排序/分页单源语义。 */
class StageANQuerySemanticsTest {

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

    private static ExecutionPlan plan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, false, null, 0, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("amount", FieldType.DECIMAL).required(),
                FieldDef.of("status", FieldType.STRING).required())));
    }

    private static CrudEngine seededEngine() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allowAll());
        ExecutionPlan plan = plan();
        engine.create(plan, Map.of("id", 1L, "amount", 30, "status", "PAID"), ctx());
        engine.create(plan, Map.of("id", 2L, "amount", 10, "status", "PENDING"), ctx());
        engine.create(plan, Map.of("id", 3L, "amount", 20, "status", "PAID"), ctx());
        return engine;
    }

    @Test
    void unknownFilterOrOrderFieldsAreRejected() {
        CrudEngine engine = seededEngine();
        ExecutionPlan plan = plan();

        assertThrows(IllegalArgumentException.class, () -> engine.query(plan,
                RecordQuery.none().withFilter("ghost", 1), ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.query(plan,
                RecordQuery.none().withOrder(RecordQuery.Order.asc("ghost")), ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.query(plan,
                RecordQuery.none().withFilter("amount", 10).withOrder(RecordQuery.Order.desc("nope")),
                ctx()));
        // 声明字段不受限
        assertDoesNotThrow(() -> engine.query(plan,
                RecordQuery.none().withFilter("status", "PAID")
                        .withOrder(RecordQuery.Order.desc("amount")), ctx()));
    }

    @Test
    void filterSortAndPageShareSingleSemantics() {
        CrudEngine engine = seededEngine();
        ExecutionPlan plan = plan();

        RecordQueryResult paged = engine.query(plan,
                RecordQuery.none()
                        .withFilter("status", "PAID")
                        .withOrder(RecordQuery.Order.desc("amount"))
                        .page(1, 1), ctx());
        assertEquals(2, paged.total(), "total 应为权限过滤后的全量");
        assertEquals(1, paged.items().size());
        assertEquals(1L, ((Number) paged.items().get(0).get("id")).longValue(), "amount=30 应排首位");

        RecordQueryResult page2 = engine.query(plan,
                RecordQuery.none()
                        .withFilter("status", "PAID")
                        .withOrder(RecordQuery.Order.desc("amount"))
                        .page(2, 1), ctx());
        assertEquals(3L, ((Number) page2.items().get(0).get("id")).longValue());

        // 不分页返回全部（统计场景）
        RecordQueryResult all = engine.query(plan, RecordQuery.none(), ctx());
        assertEquals(3, all.total());
        assertEquals(3, all.items().size());
    }

    @Test
    void recordQueriesSortAndPageIsSingleSource() {
        List<Map<String, Object>> rows = List.of(
                Map.of("amount", 20), Map.of("amount", 10), Map.of("amount", 30));
        RecordQuery query = RecordQuery.none()
                .withOrder(RecordQuery.Order.asc("amount"))
                .page(2, 2);
        List<Map<String, Object>> sliced = RecordQueries.sortAndPage(rows, query);
        assertEquals(1, sliced.size());
        assertEquals("30", String.valueOf(sliced.get(0).get("amount")));
        // 不分页时返回全量排序结果
        List<Map<String, Object>> all = RecordQueries.sortAndPage(rows, RecordQuery.none()
                .withOrder(RecordQuery.Order.desc("amount")));
        assertEquals(3, all.size());
        assertEquals("30", String.valueOf(all.get(0).get("amount")));
    }
}
