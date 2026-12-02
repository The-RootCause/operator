package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRuntimeOptionsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    @Test
    void absentNullAndEmptyAreAllEmpty() throws Exception {
        assertSame(AgentRuntimeOptions.EMPTY, AgentRuntimeOptions.parse((JsonNode) null));
        assertSame(AgentRuntimeOptions.EMPTY, AgentRuntimeOptions.parse(json("null")));
        assertTrue(AgentRuntimeOptions.parse(json("{}")).isEmpty());
        assertNull(AgentRuntimeOptions.canonicalize(json("{}")), "{} is stored as SQL NULL");
        assertTrue(AgentRuntimeOptions.EMPTY.inheritsSharedInstructions());
        assertTrue(AgentRuntimeOptions.EMPTY.inheritsGuardrails());
        assertFalse(AgentRuntimeOptions.EMPTY.isDirectTool());
    }

    @Test
    void parsesInheritanceSwitchesAndDirectTool() throws Exception {
        AgentRuntimeOptions options = AgentRuntimeOptions.parse(json("""
                {"inheritSharedInstructions": false, "inheritGuardrails": true,
                 "directTool": {"tool": "request_human_handoff",
                                "arguments": {"reason": "{{input.reason}}", "priority": 2},
                                "message": {"select": "{{state.language}}", "cases": {"de": "Gleich.", "fr": "Bientot."},
                                            "default": "Shortly."}}}"""));
        assertFalse(options.inheritsSharedInstructions());
        assertTrue(options.inheritsGuardrails());
        assertEquals("request_human_handoff", options.directTool().tool());
        assertEquals(2, options.directTool().arguments().get("priority").asInt());
        assertTrue(options.directTool().message().isSwitch());
        assertEquals("Gleich.", options.directTool().message().pick(" de "));
        assertEquals("Bientot.", options.directTool().message().pick("FR"));
        assertEquals("Shortly.", options.directTool().message().pick("it"));
    }

    @Test
    void canonicalFormIsKeySortedAndStable() throws Exception {
        JsonNode a = AgentRuntimeOptions.canonicalize(json("""
                {"directTool": {"message": "Hi", "tool": "t", "arguments": {"b": "2", "a": "1"}}, "inheritGuardrails": false}"""));
        JsonNode b = AgentRuntimeOptions.canonicalize(json("""
                {"inheritGuardrails": false, "directTool": {"tool": "t", "arguments": {"a": "1", "b": "2"}, "message": "Hi"}}"""));
        assertEquals(a.toString(), b.toString());
        assertEquals("{\"directTool\":{\"arguments\":{\"a\":\"1\",\"b\":\"2\"},\"message\":\"Hi\",\"tool\":\"t\"},\"inheritGuardrails\":false}",
                a.toString());
        // Round trip: parsing the canonical form gives the same canonical form.
        assertEquals(a, AgentRuntimeOptions.canonicalize(a));
        // Explicit nulls are dropped.
        assertEquals("{\"inheritGuardrails\":false}",
                AgentRuntimeOptions.canonicalize(json("{\"inheritGuardrails\": false, \"directTool\": null}")).toString());
    }

    @Test
    void unknownKeysAreRejectedWithTheirPath() throws Exception {
        RuntimeOptionsException root = assertThrows(RuntimeOptionsException.class,
                () -> AgentRuntimeOptions.parse(json("{\"retreival\": {}}")));
        assertEquals("retreival", root.path());
        assertTrue(root.getMessage().contains("unknown runtime option 'retreival'"));
        RuntimeOptionsException nested = assertThrows(RuntimeOptionsException.class,
                () -> AgentRuntimeOptions.parse(json("{\"directTool\": {\"tool\": \"t\", \"message\": \"m\", \"model\": \"x\"}}")));
        assertEquals("directTool.model", nested.path());
    }

    @Test
    void validationErrorsNameTheField() throws Exception {
        assertPath("", "[]");
        assertPath("inheritGuardrails", "{\"inheritGuardrails\": \"no\"}");
        assertPath("directTool.tool", "{\"directTool\": {\"message\": \"m\"}}");
        assertPath("directTool.tool", "{\"directTool\": {\"tool\": \"has space\", \"message\": \"m\"}}");
        assertPath("directTool.message", "{\"directTool\": {\"tool\": \"t\"}}");
        assertPath("directTool.message", "{\"directTool\": {\"tool\": \"t\", \"message\": \"  \"}}");
        assertPath("directTool.arguments", "{\"directTool\": {\"tool\": \"t\", \"arguments\": [], \"message\": \"m\"}}");
        assertPath("directTool.message.select", "{\"directTool\": {\"tool\": \"t\", \"message\": {\"cases\": {\"a\": \"b\"}, \"default\": \"d\"}}}");
        assertPath("directTool.message.cases", "{\"directTool\": {\"tool\": \"t\", \"message\": {\"select\": \"x\", \"cases\": {}, \"default\": \"d\"}}}");
        assertPath("directTool.message.cases.de", "{\"directTool\": {\"tool\": \"t\", \"message\": {\"select\": \"x\", \"cases\": {\"de\": 1}, \"default\": \"d\"}}}");
        assertPath("directTool.message.default", "{\"directTool\": {\"tool\": \"t\", \"message\": {\"select\": \"x\", \"cases\": {\"de\": \"a\"}}}}");
    }

    @Test
    void lenientParseDegradesToEmpty() throws Exception {
        assertSame(AgentRuntimeOptions.EMPTY, AgentRuntimeOptions.lenient(json("{\"nope\": 1}")));
    }

    @Test
    void parseMapAcceptsYamlShapedMaps() {
        AgentRuntimeOptions options = AgentRuntimeOptions.parseMap(java.util.Map.of("inheritSharedInstructions", false));
        assertFalse(options.inheritsSharedInstructions());
    }

    @Test
    void everyKnownKeyIsListed() {
        assertEquals(java.util.List.of("inheritSharedInstructions", "inheritGuardrails", "directTool", "skills", "guardrails", "retrieval", "routing"),
                AgentRuntimeOptions.knownKeys());
    }

    private static void assertPath(String path, String body) throws Exception {
        RuntimeOptionsException e = assertThrows(RuntimeOptionsException.class, () -> AgentRuntimeOptions.parse(json(body)));
        assertEquals(path, e.path(), e.getMessage());
    }
}
