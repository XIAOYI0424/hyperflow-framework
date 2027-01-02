package io.github.xiaoyi0424.hyperflow.adapters.config;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PushConfigCenterTest {

    @Test
    void pushAndRollbackVersions() {
        PushConfigCenter center = new PushConfigCenter();
        int v1 = center.push(Map.of("limit", "100"));
        int v2 = center.push(Map.of("limit", "200"));
        assertEquals(1, v1);
        assertEquals(2, v2);
        assertEquals("200", center.get("limit").orElseThrow());

        assertTrue(center.rollbackTo(v1));
        assertEquals("100", center.get("limit").orElseThrow());
        assertEquals(v1, center.version());
        assertFalse(center.rollbackTo(999));
    }

    @Test
    void nullConfigIsTreatedAsEmptyInsteadOfBareNpe() {
        PushConfigCenter center = new PushConfigCenter();
        assertEquals(1, center.push(null));
        assertTrue(center.get("limit").isEmpty());
    }
}
