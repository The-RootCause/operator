package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.ExecutionContext;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code AgentAssemblerImpl.addGrantedTools} is exercised directly here (not through the full
 * {@code assemble()} path, which needs a live {@code ChatModelFactory}/{@code
 * KnowledgeRetrieverFactory}/etc. this behavior doesn't touch) to verify a grant's {@code
 * descriptionOverride} replaces the {@link ToolSpecification} shown to the model while leaving the
 * tool's own name/parameters — and, separately, its execution path — untouched.
 */
class AgentAssemblerImplDescriptionOverrideTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void descriptionOverrideReplacesSpecDescriptionOnlyWhenPresent() {
        UUID overriddenToolId = UUID.randomUUID();
        UUID plainToolId = UUID.randomUUID();
        Tool overriddenTool = tool(overriddenToolId, "overridden-tool", "original description");
        Tool plainTool = tool(plainToolId, "plain-tool", "plain description");

        ToolSpecFactory toolSpecFactory = Mockito.mock(ToolSpecFactory.class);
        ToolExecutor noopExecutor = (request, memoryId) -> "ok";
        Mockito.when(toolSpecFactory.specificationFor(Mockito.eq(overriddenTool), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(specFor(overriddenTool));
        Mockito.when(toolSpecFactory.specificationFor(Mockito.eq(plainTool), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(specFor(plainTool));
        Mockito.when(toolSpecFactory.executorFor(Mockito.eq(overriddenTool), Mockito.any())).thenReturn(noopExecutor);
        Mockito.when(toolSpecFactory.executorFor(Mockito.eq(plainTool), Mockito.any())).thenReturn(noopExecutor);

        AgentAssemblerImpl assembler =
                new AgentAssemblerImpl(null, toolSpecFactory, null, null, null, null, null, null, null, null, null,
                        com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty());

        AssemblyRequest.GrantConstraints override =
                new AssemblyRequest.GrantConstraints("Overridden description for the model", objectMapper.createObjectNode());
        AssemblyRequest request = new AssemblyRequest(
                testAgent(),
                null,
                null,
                List.of(overriddenTool, plainTool),
                List.of(),
                Map.of(),
                null,
                null,
                List.of(),
                null,
                new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH),
                null,
                Map.of(overriddenToolId, override), Map.of(), null, null);

        Map<ToolSpecification, ToolExecutor> toolMap = new LinkedHashMap<>();
        assembler.addGrantedTools(request, toolMap, objectMapper.createObjectNode(), objectMapper.createObjectNode());

        assertEquals(2, toolMap.size());
        Map<String, String> descriptionsByName = new LinkedHashMap<>();
        toolMap.keySet().forEach(spec -> descriptionsByName.put(spec.name(), spec.description()));
        assertEquals("Overridden description for the model", descriptionsByName.get("overridden-tool"));
        assertEquals("plain description", descriptionsByName.get("plain-tool"));
    }

    private Tool tool(UUID id, String slug, String description) {
        return new Tool(id, UUID.randomUUID(), slug, "tools/" + slug + "/tool.yaml", ToolKind.HTTP,
                objectMapper.createObjectNode(), description, objectMapper.createObjectNode(),
                null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }

    private ToolSpecification specFor(Tool tool) {
        return ToolSpecification.builder()
                .name(tool.slug())
                .description(tool.description())
                .parameters(JsonObjectSchema.builder().build())
                .build();
    }

    private Agent testAgent() {
        return new Agent(UUID.randomUUID(), UUID.randomUUID(), "test-agent", "agents/test-agent/agent.yaml",
                "Test Agent", null, "instructions", null, null, UUID.randomUUID(), null, objectMapper.createObjectNode(), null,
                null, null, SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
    }
}
