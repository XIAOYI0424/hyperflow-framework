package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AO 验收：类型化列上真实 WHERE + ORDER BY SQL 下推（分页仍由引擎权限后执行）。 */
class TypedJdbcQueryPushdownTest {

    private static ExecutionPlan orderPlan() {
        return new ModelCompiler().compile(new ModelDef("Order", 1, true, "owner_user_id", 0,
                List.of(FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("tenant_id", FieldType.STRING).required(),
                        FieldDef.of("owner_user_id", FieldType.STRING).required(),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("status", FieldType.STRING))));
    }

    private static JDBCDataSource dataSource(String url) {
        JDBCDataSource ds = new JDBCDataSource();
        ds.setUrl(url);
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    private static String fileUrl(Path dir, String name) {
        String base = dir.resolve(name).toAbsolutePath().toString().replace('\\', '/');
        return "jdbc:hsqldb:file:" + base + ";shutdown=true";
    }

    @Test
    void orderByAndFiltersPushDownAsRealSql(@TempDir Path dir) {
        String url = fileUrl(dir, "pushdown_db");
        TypedJdbcRecordStore store = new TypedJdbcRecordStore(dataSource(url), orderPlan());
        ExecutionPlan plan = orderPlan();
        store.insert("t_order", "1", Map.of("id", 1L, "tenant_id", "t1",
                "owner_user_id", "alice", "amount", new BigDecimal("30.5"), "status", "PAID"));
        store.insert("t_order", "2", Map.of("id", 2L, "tenant_id", "t1",
                "owner_user_id", "bob", "amount", new BigDecimal("10.0"), "status", "PENDING"));
        store.insert("t_order", "3", Map.of("id", 3L, "tenant_id", "t1",
                "owner_user_id", "alice", "amount", new BigDecimal("20.0"), "status", "PAID"));

        // 等值过滤 + 数值 ORDER BY DESC 下推（DECIMAL 列按数值序，非字符串序）
        List<Map<String, Object>> rows = store.find("t_order", RecordQuery.none()
                .withFilter("status", "PAID")
                .withOrder(RecordQuery.Order.desc("amount")));
        assertEquals(2, rows.size());
        assertEquals(1L, rows.get(0).get("id"), "amount=30.5 应按数值序排首位");
        assertEquals(3L, rows.get(1).get("id"));

        // 数值字符串过滤对 LONG/DECIMAL 列归一化（与 RecordQuery.matches 语义一致）
        List<Map<String, Object>> numericFilter = store.find("t_order",
                RecordQuery.none().withFilter("amount", "20.0"));
        assertEquals(1, numericFilter.size());
        assertEquals(3L, numericFilter.get(0).get("id"));

        // 多列排序：先 status ASC 再 amount DESC
        List<Map<String, Object>> multi = store.find("t_order", RecordQuery.none()
                .withOrder(RecordQuery.Order.asc("status"))
                .withOrder(RecordQuery.Order.desc("amount")));
        assertEquals(3, multi.size());
        assertEquals(1L, multi.get(0).get("id"));
        assertEquals(3L, multi.get(1).get("id"));
        assertEquals(2L, multi.get(2).get("id"));

        // fail-closed：未声明字段拒绝（null 过滤值在 RecordQuery 构造层即被拒绝）
        assertThrows(IllegalArgumentException.class, () -> store.find("t_order",
                RecordQuery.none().withFilter("ghost", "x")));
        assertThrows(NullPointerException.class,
                () -> RecordQuery.none().withFilter("status", null));
        assertThrows(IllegalArgumentException.class, () -> store.find("t_order",
                RecordQuery.none().withOrder(RecordQuery.Order.desc("ghost"))));
    }
}
