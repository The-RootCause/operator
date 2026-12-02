package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Closes another of the three "never templated" gaps: {@code Tool.triggerGuidance()} used to be
 * folded into the model-facing description via plain string concatenation, with no {@code
 * VariableResolver} pass — see {@code ToolSpecFactoryImpl.descriptionWithTriggerGuidance}.
 */
class ToolSpecFactoryImplTriggerGuidanceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void resolvesStateAndVarsPlaceholdersInTriggerGuidance() throws Exception {
        ToolSpecFactoryImpl factory = new ToolSpecFactoryImpl(null, null, null, new com.platform.langchain4j.observability.ToolSecretParamRegistry());
        JsonNode state = objectMapper.readTree("{\"region\":\"EU\"}");
        JsonNode vars = objectMapper.readTree("{\"threshold\":\"100\"}");

        Tool tool = tool("Use this to look up an invoice.", "Only when state.region is {{state.region}} and amount exceeds {{vars.threshold}}.");

        ToolSpecification spec = factory.specificationFor(tool, null, state, vars);

        assertTrue(spec.description().contains("Only when state.region is EU and amount exceeds 100."),
                "description was: " + spec.description());
    }

    @Test
    void triggerGuidanceWithoutTemplateSyntaxPassesThroughUnchanged() {
        ToolSpecFactoryImpl factory = new ToolSpecFactoryImpl(null, null, null, new com.platform.langchain4j.observability.ToolSecretParamRegistry());
        Tool tool = tool("Description.", "Use when the user asks about billing.");

        ToolSpecification spec = factory.specificationFor(tool, null, null, null);

        assertEquals("Description.\n\nWhen to use this tool: Use when the user asks about billing.", spec.description());
    }

    private Tool tool(String description, String triggerGuidance) {
        return new Tool(UUID.randomUUID(), UUID.randomUUID(), "invoice-lookup", "tools/invoice-lookup/tool.yaml",
                ToolKind.HTTP, objectMapper.createObjectNode(), description, objectMapper.createObjectNode(),
                null, triggerGuidance, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }
}
