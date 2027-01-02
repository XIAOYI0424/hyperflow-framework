package io.github.xiaoyi0424.hyperflow.adapters.store;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 AR：存储监控装饰器——计数/失败/耗时统计与 Prometheus 渲染，语义透传。 */
class InstrumentedRecordStoreTest {

    private static final class ThrowingStore implements io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort {
        private final io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore delegate =
                new io.github.xiaoyi0424.hyperflow.adapters.store.InMemoryRecordStore();

        @Override
        public void insert(String model, String id, Map<String, Object> record) {
            if ("boom".equals(id)) {
                throw new IllegalStateException("planned failure");
            }
            delegate.insert(model, id, record);
        }

        @Override
        public java.util.Optional<Map<String, Object>> findById(String model, String id) {
            return delegate.findById(model, id);
        }

        @Override
        public java.util.List<Map<String, Object>> findAll(String model) {
            return delegate.findAll(model);
        }

        @Override
        public void update(String model, String id, Map<String, Object> record) {
            delegate.update(model, id, record);
        }

        @Override
        public void delete(String model, String id) {
            delegate.delete(model, id);
        }
    }

    @Test
    void countsFailuresAndLatencyPerModelOp() {
        InstrumentedRecordStore store = new InstrumentedRecordStore(new ThrowingStore());
        store.insert("t_order", "1", Map.of("id", 1));
        assertThrows(IllegalStateException.class,
                () -> store.insert("t_order", "boom", Map.of("id", 2)));
        store.insert("t_order", "3", Map.of("id", 3));
        store.insert("t_item", "1", Map.of("id", 1));
        store.findAll("t_order");
        store.findById("t_order", "1");
        store.delete("t_item", "1");

        var snapshot = store.snapshot();
        var insertOrder = row(snapshot, "t_order", "insert");
        assertEquals(3, ((Number) insertOrder.get("count")).longValue(), "count 为尝试次数（含失败）");
        assertEquals(1, ((Number) insertOrder.get("failures")).longValue());
        assertTrue(((Number) insertOrder.get("totalMs")).doubleValue() >= 0);
        var findAll = row(snapshot, "t_order", "findAll");
        assertEquals(1, ((Number) findAll.get("count")).longValue());
        assertEquals(0, ((Number) findAll.get("failures")).longValue());
        assertNotNull(row(snapshot, "t_item", "delete"));

        // 语义透传：写入的数据真实存在
        assertTrue(store.findById("t_order", "1").isPresent());
    }

    @Test
    void rendersPrometheusStoreMetrics() {
        InstrumentedRecordStore store = new InstrumentedRecordStore(new ThrowingStore());
        store.insert("t_order", "1", Map.of("id", 1));
        String text = store.renderPrometheus("hyperflow");
        assertTrue(text.contains("hyperflow_store_total{model=\"t_order\",op=\"insert\"} 1"));
        assertTrue(text.contains("# HELP hyperflow_store_total"));
        assertTrue(text.contains("# TYPE hyperflow_store_failures gauge"));
        assertTrue(text.contains("hyperflow_store_avg_ms{model=\"t_order\",op=\"insert\"}"));
    }

    private static Map<String, Object> row(java.util.List<Map<String, Object>> snapshot,
                                           String model, String op) {
        return snapshot.stream()
                .filter(r -> model.equals(r.get("model")) && op.equals(r.get("op")))
                .findFirst().orElseThrow();
    }
}
