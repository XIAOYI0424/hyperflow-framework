package io.github.xiaoyi0424.hyperflow.action.crud;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.spi.cache.CachePort;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.permission.PermissionProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段 Y：CrudEngine 字段校验规则与 cacheTtlSec 读缓存/写失效。 */
class CrudEngineRulesCacheTest {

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

    private static ExecutionPlan productPlan() {
        ModelDef model = new ModelDef("Product", 1, true, "owner_user_id", 30, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("tenant_id", FieldType.STRING).required(),
                FieldDef.of("owner_user_id", FieldType.STRING).required(),
                FieldDef.of("name", FieldType.STRING).required(),
                FieldDef.of("price", FieldType.DECIMAL).required(),
                FieldDef.of("status", FieldType.STRING)))
                .withFieldRule("price", new FieldRule(0.01, 1000.0, null, null, null, null))
                .withFieldRule("status", new FieldRule(null, null, Set.of("PENDING", "PAID"), null, null, null))
                .withFieldRule("name", new FieldRule(null, null, null, "^[a-z0-9-]+$", 2, 12));
        return new ModelCompiler().compile(model);
    }

    @Test
    void fieldRulesAreEnforcedOnCreate() {
        CrudEngine engine = new CrudEngine(new CrudEngineTest.MapRecordStore(), allowAll());
        ExecutionPlan plan = productPlan();

        Map<String, Object> created = engine.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice", "name", "phone-1", "price", 10.5, "status", "PENDING"),
                ctx());
        assertEquals("t1", created.get("tenant_id"));

        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "phone-2", "price", -1),
                ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "phone-2", "price", 2000),
                ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "phone-2", "price", 10, "status", "BAD"),
                ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "UPPER", "price", 10),
                ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "a", "price", 10),
                ctx()));
        assertThrows(IllegalArgumentException.class, () -> engine.create(plan,
                Map.of("id", 2L, "owner_user_id", "alice", "name", "toolongname123", "price", 10),
                ctx()));

        // 可选字段缺省仍可创建
        Map<String, Object> withoutStatus = engine.create(plan,
                Map.of("id", 3L, "owner_user_id", "alice", "name", "phone-3", "price", 1), ctx());
        assertEquals("phone-3", withoutStatus.get("name"));
    }

    @Test
    void cacheReadThroughAndEvictionOnWrites() {
        CountingStore store = new CountingStore(new CrudEngineTest.MapRecordStore());
        FakeCache cache = new FakeCache();
        CrudEngine engine = new CrudEngine(store, allowAll(), null, cache);
        ExecutionPlan plan = productPlan();

        engine.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice", "name", "phone", "price", 10), ctx());
        assertEquals(1, cache.evicts.get(), "创建后应失效缓存");

        store.findByIdCalls.set(0);
        assertTrue(engine.findById(plan, 1L, ctx()).isPresent());
        assertTrue(engine.findById(plan, 1L, ctx()).isPresent());
        assertEquals(1, store.findByIdCalls.get(), "第二次按 ID 查询应命中缓存，不再读存储");
        assertTrue(cache.data.containsKey("crud:Product:1"));

        engine.delete(plan, 1L, ctx());
        assertTrue(engine.findById(plan, 1L, ctx()).isEmpty());
        assertEquals(2, store.findByIdCalls.get(), "删除后缓存应失效并重新读存储");
        assertFalse(cache.data.containsKey("crud:Product:1"));
    }

    @Test
    void cacheFailureFallsBackToStore() {
        CountingStore store = new CountingStore(new CrudEngineTest.MapRecordStore());
        FakeCache failing = new FakeCache();
        failing.fail = true;
        CrudEngine engine = new CrudEngine(store, allowAll(), null, failing);
        ExecutionPlan plan = productPlan();

        engine.create(plan,
                Map.of("id", 1L, "owner_user_id", "alice", "name", "phone", "price", 10), ctx());
        assertTrue(engine.findById(plan, 1L, ctx()).isPresent());
        engine.delete(plan, 1L, ctx());
        assertTrue(engine.findById(plan, 1L, ctx()).isEmpty());
    }

    private static final class CountingStore implements RecordStorePort {
        private final RecordStorePort delegate;
        private final AtomicInteger findByIdCalls = new AtomicInteger();

        private CountingStore(RecordStorePort delegate) {
            this.delegate = delegate;
        }

        @Override
        public void insert(String model, String id, Map<String, Object> record) {
            delegate.insert(model, id, record);
        }

        @Override
        public Optional<Map<String, Object>> findById(String model, String id) {
            findByIdCalls.incrementAndGet();
            return delegate.findById(model, id);
        }

        @Override
        public List<Map<String, Object>> findAll(String model) {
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

    private static final class FakeCache implements CachePort {
        private final Map<String, Object> data = new ConcurrentHashMap<>();
        private final AtomicInteger evicts = new AtomicInteger();
        private boolean fail;

        @Override
        public Optional<Object> get(String key) {
            if (fail) {
                throw new IllegalStateException("cache down");
            }
            return Optional.ofNullable(data.get(key));
        }

        @Override
        public void put(String key, Object value, long ttlSeconds) {
            if (fail) {
                throw new IllegalStateException("cache down");
            }
            data.put(key, value);
        }

        @Override
        public void evict(String key) {
            if (fail) {
                throw new IllegalStateException("cache down");
            }
            evicts.incrementAndGet();
            data.remove(key);
        }
    }
}
