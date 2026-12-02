package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class RuntimeOptionsInputTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void absentKeepsNullOrEmptyClearsOtherwiseCanonical() throws Exception {
        JsonNode current = JSON.readTree("{\"inheritGuardrails\":false}");
        assertSame(current, RuntimeOptionsInput.resolveChange(current, null));
        assertNull(RuntimeOptionsInput.resolveChange(current, JSON.nullNode()));
        assertNull(RuntimeOptionsInput.resolveChange(current, JSON.createObjectNode()));
        assertEquals("{\"inheritSharedInstructions\":false}",
                RuntimeOptionsInput.resolveChange(current, JSON.readTree("{\"inheritSharedInstructions\":false}")).toString());
    }

    @Test
    void invalidRuntimeIsA400OnTheExactField() throws Exception {
        InvalidFieldException e = assertThrows(InvalidFieldException.class,
                () -> RuntimeOptionsInput.canonicalOrThrow(JSON.readTree("{\"directTool\": {\"tool\": \"t\"}}")));
        assertEquals("runtime.directTool.message", e.field());
        InvalidFieldException unknown = assertThrows(InvalidFieldException.class,
                () -> RuntimeOptionsInput.canonicalOrThrow(JSON.readTree("{\"notAnOption\": []}")));
        assertEquals("runtime.notAnOption", unknown.field());
        InvalidFieldException root = assertThrows(InvalidFieldException.class,
                () -> RuntimeOptionsInput.canonicalOrThrow(JSON.readTree("\"x\"")));
        assertEquals("runtime", root.field());
    }

    @Test
    void sharedTextsNullKeepsBlankClears() {
        assertEquals("old", RuntimeOptionsInput.resolveText("old", null));
        assertNull(RuntimeOptionsInput.resolveText("old", "  "));
        assertEquals("new", RuntimeOptionsInput.resolveText("old", "new"));
    }
}
