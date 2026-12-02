package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.SyncStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Closes one of the three "never templated" gaps from the variable-templating plan: prior to this,
 * {@code Agent.instructionsText()} was passed straight into LangChain4j's {@code
 * systemMessageProvider} with no {@link com.platform.langchain4j.variables.VariableResolver} call —
 * typing {@code {{state.x}}} into an agent's instructions did literally nothing. Exercises {@code
 * AgentAssemblerImpl.resolveInstructions} directly (package-private specifically for this), rather
 * than the full {@code assemble()} (which needs a real/mocked {@code ChatModelFactory} this
 * resolution logic doesn't touch).
 */
class AgentAssemblerImplInstructionsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void resolvesStateAndVarsPlaceholdersInInstructions() throws Exception {
        JsonNode vars = objectMapper.readTree("{\"companyName\":\"Acme\"}");
        JsonNode state = objectMapper.readTree("{\"customerName\":\"Ada\"}");
        InMemoryToolVariablesPort port = new InMemoryToolVariablesPort(vars, state);

        AgentAssemblerImpl assembler = new AgentAssemblerImpl(null, null, null, null, null, null, null, null, null, port, null,
                com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty());

        Agent agent = testAgent("You are {{vars.companyName}}'s assistant, helping {{state.customerName}}.");

        String resolved = assembler.resolveInstructions(agent, port.loadConversationState(UUID.randomUUID()),
                port.loadEnvironmentVariables(agent.environmentId()));

        assertEquals("You are Acme's assistant, helping Ada.", resolved);
    }

    @Test
    void resolvesSectionIterationInInstructions() throws Exception {
        JsonNode empty = objectMapper.createObjectNode();
        JsonNode state = objectMapper.readTree("{\"bookings\":[{\"name\":\"Ada\"},{\"name\":\"Bob\"}]}");
        InMemoryToolVariablesPort port = new InMemoryToolVariablesPort(empty, state);

        AgentAssemblerImpl assembler = new AgentAssemblerImpl(null, null, null, null, null, null, null, null, null, port, null,
                com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty());
        Agent agent = testAgent("Bookings: {{#state.bookings}}{{.name}} {{/state.bookings}}");

        String resolved = assembler.resolveInstructions(agent, state, empty);

        assertEquals("Bookings: Ada Bob ", resolved);
    }

    @Test
    void leavesInstructionsWithoutTemplateSyntaxUnchanged() {
        AgentAssemblerImpl assembler = new AgentAssemblerImpl(null, null, null, null, null, null, null, null, null, null, null,
                com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty());
        Agent agent = testAgent("Plain instructions, no templating at all.");

        String resolved = assembler.resolveInstructions(agent, null, null);

        assertEquals("Plain instructions, no templating at all.", resolved);
    }

    private Agent testAgent(String instructionsText) {
        return new Agent(UUID.randomUUID(), UUID.randomUUID(), "test-agent", "agents/test-agent/agent.yaml",
                "Test Agent", null, instructionsText, null, null, UUID.randomUUID(), null, objectMapper.createObjectNode(), null,
                null, null, SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
    }
}
