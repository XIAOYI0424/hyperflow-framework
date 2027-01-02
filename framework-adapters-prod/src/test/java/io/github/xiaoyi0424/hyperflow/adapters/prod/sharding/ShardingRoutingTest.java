package io.github.xiaoyi0424.hyperflow.adapters.prod.sharding;

import io.github.xiaoyi0424.hyperflow.adapters.prod.ProductionAdapterBootstrap;
import io.github.xiaoyi0424.hyperflow.adapters.store.JdbcRecordStore;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 补齐阶段 L 验收：分库分表路由 + 读写分离（真实 HSQLDB 多库）。 */
class ShardingRoutingTest {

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
    void shardsRouteByIdConsistentlyAndMergeFindAll(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        JdbcRecordStore shard0 = new JdbcRecordStore(dataSource(fileUrl(dir, "shard0")));
        JdbcRecordStore shard1 = new JdbcRecordStore(dataSource(fileUrl(dir, "shard1")));
        ShardingRecordStore sharding = new ShardingRecordStore(List.of(shard0, shard1));

        for (long id = 0; id < 20; id++) {
            sharding.insert("t_order", String.valueOf(id), Map.of("id", id, "amount", id * 10.0));
        }
        // 路由一致性：任意 ID 的读/改/删都命中同一分片
        for (long id = 0; id < 20; id++) {
            assertEquals(id * 10.0, ((Number) sharding.findById("t_order", String.valueOf(id))
                    .orElseThrow().get("amount")).doubleValue());
        }
        assertEquals(20, sharding.findAll("t_order").size(), "广播合并全部分片");
        assertEquals(20, shard0.findAll("t_order").size() + shard1.findAll("t_order").size());
        assertTrue(shard0.findAll("t_order").size() > 0 && shard1.findAll("t_order").size() > 0,
                "哈希分片应使两库均有数据");

        sharding.update("t_order", "5", Map.of("id", 5L, "amount", 999.0));
        assertEquals(999.0, ((Number) sharding.findById("t_order", "5").orElseThrow().get("amount")).doubleValue());
        sharding.delete("t_order", "5");
        assertTrue(sharding.findById("t_order", "5").isEmpty());
        assertEquals(19, sharding.findAll("t_order").size());
    }

    @Test
    void readWriteSplittingWritesPrimaryAndReadsRoundRobin(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        // 主从指向同一物理库：仅验证写主/读轮询路由逻辑，主从一致性由底层复制负责
        JDBCDataSource ds = dataSource(fileUrl(dir, "rwdb"));
        RecordStorePort primary = new JdbcRecordStore(ds);
        RecordStorePort replica = new JdbcRecordStore(ds);
        ReadWriteSplittingStore rw = new ReadWriteSplittingStore(primary, List.of(replica));

        for (int i = 0; i < 5; i++) {
            rw.insert("t_order", String.valueOf(i), Map.of("id", (long) i, "amount", (double) i));
        }
        for (int i = 0; i < 6; i++) {
            assertTrue(rw.findById("t_order", String.valueOf(i % 5)).isPresent(), "轮询读命中数据");
        }
        assertEquals(6, rw.readDistributionCursor(), "读轮询游标推进");
        assertTrue(rw.findAll("t_order").size() >= 5);

        rw.update("t_order", "1", Map.of("id", 1L, "amount", 111.0));
        assertEquals(111.0, ((Number) rw.findById("t_order", "1").orElseThrow().get("amount")).doubleValue());
        rw.delete("t_order", "1");
        assertTrue(rw.findById("t_order", "1").isEmpty());
    }

    @Test
    void routingStoresDelegateVersionCasAndBatch(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        JdbcRecordStore shard0 = new JdbcRecordStore(dataSource(fileUrl(dir, "sv0")));
        JdbcRecordStore shard1 = new JdbcRecordStore(dataSource(fileUrl(dir, "sv1")));
        ShardingRecordStore sharding = new ShardingRecordStore(List.of(shard0, shard1));

        sharding.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertEquals(1L, sharding.versionOf("t_order", "1"), "versionOf 应按主键路由到分片");
        assertTrue(sharding.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 20.0)));
        assertEquals(2L, sharding.versionOf("t_order", "1"));
        assertFalse(sharding.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 30.0)),
                "版本不匹配时 CAS 失败");

        // 单分片批量原子写：中途主键冲突时整批回滚
        List<RecordOperation> sameShard = List.of(
                new RecordOperation(RecordOperation.Type.INSERT, "t_order", "a", Map.of("id", "a", "amount", 1.0)),
                new RecordOperation(RecordOperation.Type.INSERT, "t_order", "a", Map.of("id", "a", "amount", 2.0)));
        assertThrows(IllegalArgumentException.class, () -> sharding.batch(sameShard));
        assertTrue(sharding.findById("t_order", "a").isEmpty(), "失败批次不得残留部分写入");

        // 跨分片批量写：显式拒绝，避免静默部分提交
        int idx0 = Math.floorMod("a".hashCode(), 2);
        String otherShardId = null;
        for (int i = 0; i < 100; i++) {
            String candidate = "k" + i;
            if (Math.floorMod(candidate.hashCode(), 2) != idx0) {
                otherShardId = candidate;
                break;
            }
        }
        assertNotNull(otherShardId, "应找到落在另一分片的 ID");
        List<RecordOperation> crossShard = List.of(
                new RecordOperation(RecordOperation.Type.INSERT, "t_order", "a", Map.of("id", "a", "amount", 1.0)),
                new RecordOperation(RecordOperation.Type.INSERT, "t_order", otherShardId,
                        Map.of("id", otherShardId, "amount", 2.0)));
        assertThrows(UnsupportedOperationException.class, () -> sharding.batch(crossShard));

        // 读写分离：versionOf / CAS / batch 必须走主库，不受从库复制延迟影响
        JDBCDataSource rwDs = dataSource(fileUrl(dir, "rw_version"));
        RecordStorePort primary = new JdbcRecordStore(rwDs);
        ReadWriteSplittingStore rw = new ReadWriteSplittingStore(primary, List.of(new InMemoryStore()));
        rw.insert("t_order", "1", Map.of("id", 1L, "amount", 10.0));
        assertEquals(1L, rw.versionOf("t_order", "1"));
        assertTrue(rw.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 20.0)));
        assertFalse(rw.casUpdate("t_order", "1", 1L, Map.of("id", 1L, "amount", 30.0)));
        rw.batch(List.of(new RecordOperation(RecordOperation.Type.INSERT, "t_order", "2",
                Map.of("id", 2L, "amount", 40.0))));
        assertTrue(primary.findById("t_order", "2").isPresent(), "batch 应写入主库");
    }

    @Test
    void recordStoreProbeBindsIntoProductionBootstrap() {
        ProductionAdapterBootstrap bootstrap = new ProductionAdapterBootstrap();
        ShardingRecordStore sharding = new ShardingRecordStore(
                List.of(new InMemoryStore(), new InMemoryStore()));
        bootstrap.bindProbe("recordStore", () -> sharding.shards().size() == 2);
        @SuppressWarnings("unchecked")
        Map<String, Object> adapters = (Map<String, Object>) bootstrap.healthSnapshot().get("adapters");
        assertEquals(Boolean.TRUE,
                ((Map<String, Object>) adapters.get("recordStore")).get("healthy"),
                "分片路由健康探针绑定 recordStore 端口");
    }

    static final class InMemoryStore implements RecordStorePort {
        private final Map<String, Map<String, Object>> records = new java.util.concurrent.ConcurrentHashMap<>();

        @Override
        public void insert(String model, String id, Map<String, Object> record) {
            records.put(id, Map.copyOf(record));
        }

        @Override
        public java.util.Optional<Map<String, Object>> findById(String model, String id) {
            Map<String, Object> record = records.get(id);
            return record == null ? java.util.Optional.empty() : java.util.Optional.of(record);
        }

        @Override
        public List<Map<String, Object>> findAll(String model) {
            return List.copyOf(records.values());
        }

        @Override
        public void update(String model, String id, Map<String, Object> record) {
            records.put(id, Map.copyOf(record));
        }

        @Override
        public void delete(String model, String id) {
            records.remove(id);
        }
    }
}
