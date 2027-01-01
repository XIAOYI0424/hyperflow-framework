package io.github.xiaoyi0424.hyperflow.domain;

import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JsonCommandTest {

    @Test
    void accessorsReadTypedValuesFromBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "phone");
        body.put("count", 3);
        body.put("ratio", 1.5);
        body.put("flag", "true");
        JsonCommand command = new JsonCommand(body);

        assertEquals("phone", command.requiredString("name"));
        assertEquals("phone", command.string("name"));
        assertNull(command.string("absent"));
        assertEquals(3L, command.requiredLong("count"));
        assertEquals(1L, command.requiredLong("ratio"));
        assertTrue(command.booleanValue("flag", false));
        assertTrue(command.booleanValue("absent", true));
    }

    @Test
    void invalidOrMissingValuesAreRejected() {
        JsonCommand command = new JsonCommand(Map.of("textNumber", "12", "blank", " ", "text", "abc"));
        assertEquals(12L, command.requiredLong("textNumber"));

        assertThrows(IllegalArgumentException.class, () -> command.requiredString("absent"));
        assertThrows(IllegalArgumentException.class, () -> command.requiredString("blank"));
        assertThrows(IllegalArgumentException.class, () -> command.requiredLong("absent"));
        assertThrows(IllegalArgumentException.class, () -> command.requiredLong("text"));
    }

    @Test
    void bodyIsNullSafeAndImmutable() {
        JsonCommand empty = new JsonCommand(null);
        assertTrue(empty.body().isEmpty());

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("k", "v");
        JsonCommand command = new JsonCommand(source);
        source.put("k2", "v2");
        assertFalse(command.body().containsKey("k2"));
        assertThrows(UnsupportedOperationException.class, () -> command.body().put("x", 1));
    }
}
