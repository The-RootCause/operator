package com.platform.application.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.variables.ToolVariablesPort;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@code POST /api/v1/tools/test-run}'s backing service against both testable tool
 * kinds, using a fake {@link ToolVariablesPort} in place of a real database — this module has no
 * test-container/embedded-Postgres infra yet, and {@link ToolTestRunService} itself never touches
 * persistence directly (that's exactly what the port seam is for).
 */
class ToolTestRunServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void javascriptToolReturnsOutputAndConsoleLogs() throws Exception {
        ToolTestRunService service = new ToolTestRunService(FakeToolVariablesPort.empty(), objectMapper);
        JsonNode binding = objectMapper.readTree("""
                {"code": "console.log('hi', input.name); ({greeting: 'hello ' + input.name});"}
                """);

        ToolTestRunService.TestRunResult result = service.run(
                ToolKind.JAVASCRIPT, null, binding, objectMapper.readTree("{\"name\":\"Ada\"}"), null, null);

        assertTrue(result.success(), result.error());
        assertEquals(1, result.consoleLogs().size());
        assertEquals("log", result.consoleLogs().get(0).level());
        assertTrue(result.consoleLogs().get(0).message().contains("Ada"));
        assertTrue(result.durationMs() >= 0);
    }

    @Test
    void httpToolResolvesVarsAndConversationIdIsOptional() throws Exception {
        // No live server needed for this assertion — an unreachable host still exercises the
        // whole request-build/templating path and lands on the "not success" branch cleanly rather
        // than throwing out of the service.
        ToolTestRunService service = new ToolTestRunService(FakeToolVariablesPort.empty(), objectMapper);
        JsonNode binding = objectMapper.readTree(
                "{\"url\": \"http://127.0.0.1:1/nope\", \"method\": \"GET\"}");

        ToolTestRunService.TestRunResult result =
                service.run(ToolKind.HTTP, null, binding, objectMapper.createObjectNode(), null, null);

        assertFalse(result.success());
        assertTrue(result.error() != null && !result.error().isBlank());
    }

    @Test
    void unsupportedKindIsRejectedWithIllegalArgumentException() {
        ToolTestRunService service = new ToolTestRunService(FakeToolVariablesPort.empty(), objectMapper);

        org.junit.jupiter.api.function.Executable call = () ->
                service.run(ToolKind.MCP_SERVER, null, objectMapper.createObjectNode(),
                        objectMapper.createObjectNode(), null, null);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, call);
    }

    @Test
    void secretVariableEchoedInOutputConsoleAndErrorIsRedacted() throws Exception {
        UUID envId = UUID.randomUUID();
        ToolTestRunService service = new ToolTestRunService(
                new FakeToolVariablesPort(Map.of("API_TOKEN", "demo-orders-token-main"), Map.of("REGION", "eu-west")),
                objectMapper);
        JsonNode binding = objectMapper.readTree("""
                {"code": "console.log('token=' + vars.API_TOKEN); ({auth: 'Bearer ' + vars.API_TOKEN, region: vars.REGION});"}
                """);

        ToolTestRunService.TestRunResult result =
                service.run(ToolKind.JAVASCRIPT, null, binding, objectMapper.createObjectNode(), envId, null);

        assertTrue(result.success(), result.error());
        String output = objectMapper.writeValueAsString(result.output());
        assertFalse(output.contains("demo-orders-token-main"), output);
        assertTrue(output.contains("Bearer [secret:API_TOKEN]"), output);
        assertTrue(output.contains("eu-west"), "non-secret vars must be left alone: " + output);
        assertEquals("token=[secret:API_TOKEN]", result.consoleLogs().get(0).message());

        JsonNode throwing = objectMapper.readTree("""
                {"code": "throw new Error('upstream rejected ' + vars.API_TOKEN);"}
                """);
        ToolTestRunService.TestRunResult failed =
                service.run(ToolKind.JAVASCRIPT, null, throwing, objectMapper.createObjectNode(), envId, null);
        assertFalse(failed.success());
        assertFalse(failed.error().contains("demo-orders-token-main"), failed.error());
    }

    private static final class FakeToolVariablesPort implements ToolVariablesPort {
        private final Map<UUID, Map<String, JsonNode>> saved = new HashMap<>();
        private final Map<String, String> secrets;
        private final Map<String, String> plain;

        FakeToolVariablesPort(Map<String, String> secrets, Map<String, String> plain) {
            this.secrets = secrets;
            this.plain = plain;
        }

        static FakeToolVariablesPort empty() {
            return new FakeToolVariablesPort(Map.of(), Map.of());
        }

        @Override
        public JsonNode loadEnvironmentVariables(UUID environmentId) {
            var node = new ObjectMapper().createObjectNode();
            if (environmentId != null) {
                plain.forEach(node::put);
                secrets.forEach(node::put);
            }
            return node;
        }

        @Override
        public Map<String, String> loadSecretEnvironmentVariables(UUID environmentId) {
            return environmentId == null ? Map.of() : secrets;
        }

        @Override
        public JsonNode loadConversationState(UUID conversationId) {
            return new ObjectMapper().createObjectNode();
        }

        @Override
        public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
            if (conversationId != null) {
                saved.put(conversationId, writes);
            }
        }
    }
}
