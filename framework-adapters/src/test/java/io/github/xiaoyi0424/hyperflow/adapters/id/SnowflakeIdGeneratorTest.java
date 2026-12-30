package io.github.xiaoyi0424.hyperflow.adapters.id;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SnowflakeIdGeneratorTest {

    @Test
    void generatesUniqueMonotonicIds() {
        SnowflakeIdGenerator gen = new SnowflakeIdGenerator(1, 2);
        Set<Long> ids = new HashSet<>();
        long prev = 0;
        for (int i = 0; i < 10000; i++) {
            long id = gen.nextId();
            assertTrue(id > 0);
            assertTrue(id > prev, "ID 单调递增");
            assertTrue(ids.add(id), "ID 不重复");
            prev = id;
        }
    }

    @Test
    void differentNodesProduceDifferentIds() {
        SnowflakeIdGenerator g1 = new SnowflakeIdGenerator(1, 0);
        SnowflakeIdGenerator g2 = new SnowflakeIdGenerator(2, 0);
        assertNotEquals(g1.nextId(), g2.nextId());
    }

    @Test
    void rejectsInvalidNodeConfig() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(32, 0));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(0, -1));
    }
}
