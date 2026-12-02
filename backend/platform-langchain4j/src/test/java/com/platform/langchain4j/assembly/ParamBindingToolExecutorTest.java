package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies {@link ParamBindingToolExecutor} actually overrides an LLM-supplied argument with the
 * grant's bound value at call time, against the canonical wire shape (uppercase {@code source},
 * {@code stateKey}/{@code varKey} lookup-key fields, {@code STATE}'s {@code fallback} tier, and the
 * new {@code SECRET} source) — the real runtime wiring downstream of
 * {@code AgentToolGrantService}'s already-live {@code constraints.paramBindings} read/write API.
 */
class ParamBindingToolExecutorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Captures the exact arguments string the inner executor was actually called with, and echoes
     * it back so the assertion can inspect it without a mocking framework. */
    private static final class CapturingToolExecutor implements ToolExecutor {
        String capturedArguments;

        @Override
        public String execute(ToolExecutionRequest request, Object memoryId) {
            capturedArguments = request.arguments();
            return "ok";
        }
    }

    private ToolExecutionRequest requestWithArguments(String argumentsJson) {
        return ToolExecutionRequest.builder().name("some_tool").arguments(argumentsJson).build();
    }

    @Test
    void stateSourceBindingOverridesLlmSuppliedArgument() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"invoiceId\": {\"source\": \"STATE\", \"stateKey\": \"lastInvoiceId\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.createObjectNode(),
                objectMapper.readTree("{\"lastInvoiceId\": \"INV-999\"}"));
        CapturingToolExecutor delegate = new CapturingToolExecutor();
        UUID conversationId = UUID.randomUUID();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, null, conversationId, Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"invoiceId\": \"WRONG-GUESS\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("INV-999", actualArgs.get("invoiceId").asText(),
                "the bound state value must win over the LLM's own guess");
    }

    @Test
    void stateFallbackLiteralIsUsedWhenStateKeyIsUnset() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"invoiceId\": {\"source\": \"STATE\", \"stateKey\": \"noSuchKey\", \"fallback\": \"FALLBACK-INV\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.createObjectNode(), objectMapper.createObjectNode());
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, null, UUID.randomUUID(), Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"invoiceId\": \"WRONG-GUESS\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("FALLBACK-INV", actualArgs.get("invoiceId").asText(),
                "the binding's own fallback literal must win over the LLM's guess when state is unset");
    }

    @Test
    void llmValueWinsWhenStateAndFallbackAreBothUnset() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"invoiceId\": {\"source\": \"STATE\", \"stateKey\": \"noSuchKey\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.createObjectNode(), objectMapper.createObjectNode());
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, null, UUID.randomUUID(), Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"invoiceId\": \"KEEP-ME\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("KEEP-ME", actualArgs.get("invoiceId").asText());
    }

    @Test
    void globalSourceBindingReadsVarKeyFromEnvironmentVariables() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"region\": {\"source\": \"GLOBAL\", \"varKey\": \"defaultRegion\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"defaultRegion\": \"eu-west-1\"}"), objectMapper.createObjectNode());
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, UUID.randomUUID(), null, Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"region\": \"us-east-1\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("eu-west-1", actualArgs.get("region").asText());
    }

    @Test
    void secretSourceBindingResolvesFromTheSameEnvironmentVariablesMapAsGlobal() throws Exception {
        // ToolVariablesPort.loadEnvironmentVariables already returns is_secret rows decrypted to
        // plaintext (see its own javadoc) — SECRET is just a semantically distinct label for a
        // varKey that happens to be a secret row, not a different lookup mechanism.
        JsonNode paramBindings = objectMapper.readTree(
                "{\"apiKey\": {\"source\": \"SECRET\", \"varKey\": \"upstreamApiKey\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"upstreamApiKey\": \"sk-test-secret-not-real\"}"), objectMapper.createObjectNode());
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, UUID.randomUUID(), null, Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"apiKey\": \"placeholder\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("sk-test-secret-not-real", actualArgs.get("apiKey").asText());
    }

    @Test
    void agentSourceOrMissingBindingLeavesLlmSuppliedArgumentUnchanged() throws Exception {
        // No binding at all for "city" — plain pass-through, same as today's pre-wiring behavior.
        JsonNode paramBindings = objectMapper.readTree("{\"unit\": {\"source\": \"AGENT\"}}");
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, InMemoryToolVariablesPort.empty(), null, null, Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"city\": \"Paris\", \"unit\": \"celsius\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("Paris", actualArgs.get("city").asText());
        assertEquals("celsius", actualArgs.get("unit").asText());
    }

    @Test
    void sourceIsMatchedCaseInsensitively() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"invoiceId\": {\"source\": \"state\", \"stateKey\": \"lastInvoiceId\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.createObjectNode(), objectMapper.readTree("{\"lastInvoiceId\": \"INV-777\"}"));
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, null, UUID.randomUUID(), Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"invoiceId\": \"WRONG-GUESS\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("INV-777", actualArgs.get("invoiceId").asText());
    }

    @Test
    void callerSourceBindingPullsFromExecutionContextCallerInputsByKeyField() throws Exception {
        // CALLER keeps the "key" field name — it's this grant-override layer's own field, not
        // renamed alongside STATE/GLOBAL/SECRET's stateKey/varKey.
        JsonNode paramBindings = objectMapper.readTree(
                "{\"instructions\": {\"source\": \"CALLER\", \"key\": \"task\"}}");
        Map<String, JsonNode> callerInputs = Map.of("task", TextNode.valueOf("do the thing"));
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, InMemoryToolVariablesPort.empty(), null, null, callerInputs, objectMapper);

        executor.execute(requestWithArguments("{}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("do the thing", actualArgs.get("instructions").asText());
    }

    @Test
    void unresolvedGlobalBindingLeavesLlmValueInPlaceRatherThanBlankingIt() throws Exception {
        JsonNode paramBindings = objectMapper.readTree(
                "{\"region\": {\"source\": \"GLOBAL\", \"varKey\": \"noSuchVar\"}}");
        var toolVariablesPort = new InMemoryToolVariablesPort(
                objectMapper.createObjectNode(), objectMapper.createObjectNode());
        CapturingToolExecutor delegate = new CapturingToolExecutor();

        ParamBindingToolExecutor executor = new ParamBindingToolExecutor(
                delegate, paramBindings, toolVariablesPort, UUID.randomUUID(), null, Map.of(), objectMapper);

        executor.execute(requestWithArguments("{\"region\": \"KEEP-ME\"}"), "memory-1");

        JsonNode actualArgs = objectMapper.readTree(delegate.capturedArguments);
        assertEquals("KEEP-ME", actualArgs.get("region").asText());
    }
}
