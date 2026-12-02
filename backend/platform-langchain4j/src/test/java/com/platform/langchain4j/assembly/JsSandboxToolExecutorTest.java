package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsSandboxToolExecutorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void bareScriptReadsInputStateVarsAndLogsToConsole() throws Exception {
        String code = """
                console.log('starting', input.x);
                state.set('seen', true);
                var total = input.x + vars.bonus + (state.get('counter') || 0);
                total;
                """;
        Tool tool = jsTool(code, UUID.randomUUID());
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"bonus\":10}"),
                objectMapper.readTree("{\"counter\":5}"));

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, port, UUID.randomUUID())
                .runForTest("{\"x\":1}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals(16.0, ((Number) outcome.output()).doubleValue());
        assertEquals(1, outcome.consoleLogs().size());
        assertEquals("log", outcome.consoleLogs().get(0).level());
        assertTrue(outcome.consoleLogs().get(0).message().contains("starting"));
    }

    @Test
    void mainFunctionConventionIsUsedWhenDefined() throws Exception {
        String code = """
                function main(input, state, vars) {
                    return { greeting: 'hello ' + input.name, bonus: vars.bonus };
                }
                """;
        Tool tool = jsTool(code, UUID.randomUUID());
        var port = new InMemoryToolVariablesPort(objectMapper.readTree("{\"bonus\":7}"), objectMapper.createObjectNode());

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, port, null).runForTest("{\"name\":\"Ada\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        @SuppressWarnings("unchecked")
        Map<String, Object> output = (Map<String, Object>) outcome.output();
        assertEquals("hello Ada", output.get("greeting"));
        assertEquals(7, ((Number) output.get("bonus")).intValue());
    }

    @Test
    void stateWritesArePersistedAfterSuccessfulExecution() throws Exception {
        String code = "state.set('foo', 'bar'); state.set('count', 3); 'done';";
        Tool tool = jsTool(code, null);
        var port = new InMemoryToolVariablesPort(objectMapper.createObjectNode(), objectMapper.createObjectNode());
        UUID conversationId = UUID.randomUUID();

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, port, conversationId).runForTest("{}");

        assertTrue(outcome.success(), outcome.errorMessage());
        Map<String, JsonNode> saved = port.savedWrites.get(conversationId);
        assertEquals("bar", saved.get("foo").asText());
        assertEquals(3, saved.get("count").asInt());
    }

    @Test
    void hostClassLookupIsBlocked() throws Exception {
        String code = "Java.type('java.lang.Runtime').getRuntime().exec('id');";
        Tool tool = jsTool(code, null);

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null)
                .runForTest("{}");

        assertFalse(outcome.success(), "host escape via Java.type must not succeed");
    }

    @Test
    void hostClassLookupViaSystemPropertiesIsBlocked() throws Exception {
        // A second, differently-shaped escape attempt: even if a script somehow got a reference to
        // a Java object (it doesn't, here), arbitrary host class lookup by name must still be denied.
        String code = "typeof Java !== 'undefined' ? Java.type('java.lang.System').getProperty('user.home') : (function(){throw new Error('no Java global')})();";
        Tool tool = jsTool(code, null);

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null)
                .runForTest("{}");

        assertFalse(outcome.success(), "host escape must not succeed regardless of shape");
    }

    @Test
    @Timeout(10)
    void runawayScriptIsInterruptedByWatchdog() throws Exception {
        String code = "while (true) {}";
        Tool tool = jsTool(code, null);
        JsSandboxToolExecutor executor =
                new JsSandboxToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null, Duration.ofMillis(300));

        ToolTestOutcome outcome = executor.runForTest("{}");

        assertFalse(outcome.success());
        assertTrue(outcome.errorMessage().toLowerCase().contains("time limit")
                || outcome.errorMessage().toLowerCase().contains("cancel"));
    }

    @Test
    void missingCodeBindingIsAFailureNotAnException() {
        Tool tool = new Tool(UUID.randomUUID(), null, "broken", "tools/broken/tool.yaml", ToolKind.JAVASCRIPT,
                null, "test", objectMapper.createObjectNode(), null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);

        ToolTestOutcome outcome = new JsSandboxToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null)
                .runForTest("{}");

        assertFalse(outcome.success());
        assertEquals(List.of(), outcome.consoleLogs());
    }

    private Tool jsTool(String code, UUID environmentId) throws Exception {
        JsonNode binding = objectMapper.readTree(objectMapper.writeValueAsString(Map.of("code", code)));
        return new Tool(UUID.randomUUID(), environmentId, "test-js-tool", "tools/test-js-tool/tool.yaml",
                ToolKind.JAVASCRIPT, null, "test", binding, null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }
}
