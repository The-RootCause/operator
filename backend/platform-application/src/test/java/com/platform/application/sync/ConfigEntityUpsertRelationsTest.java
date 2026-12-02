package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.AgentRelationsService;
import com.platform.domain.ToolKind;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A git sync reconciles agent.yaml relations into the join tables, after every entity of the push exists. */
class ConfigEntityUpsertRelationsTest {

    private static final UUID ENV = UUID.randomUUID();

    private AgentRepository agents;
    private ToolRepository tools;
    private AgentRelationsService relations;
    private ConfigEntityUpsertService service;
    private final Map<String, AgentEntity> stored = new HashMap<>();

    @BeforeEach
    void setUp() {
        agents = mock(AgentRepository.class);
        tools = mock(ToolRepository.class);
        relations = mock(AgentRelationsService.class);
        com.platform.application.definition.DefinitionRepositories repos = com.platform.application.definition.DefinitionTypesFixture.repos(
                agents, tools, null, null, null, null, null, null, null, null, null, new ObjectMapper(),
                com.platform.application.TestProviders.of(relations), com.platform.application.TestProviders.empty(),
                com.platform.application.TestProviders.empty());
        service = new ConfigEntityUpsertService(com.platform.application.definition.DefinitionTypesFixture.registry(repos), agents);
        when(agents.findByEnvironmentIdAndSlug(eq(ENV), any())).thenAnswer(i -> Optional.ofNullable(stored.get((String) i.getArgument(1))));
        when(agents.save(any(AgentEntity.class))).thenAnswer(i -> {
            AgentEntity a = i.getArgument(0);
            if (a.getId() == null) {
                a.setId(UUID.randomUUID());
            }
            stored.put(a.getSlug(), a);
            return a;
        });
        when(tools.findByEnvironmentIdAndSlug(eq(ENV), any())).thenReturn(Optional.empty());
        when(tools.save(any(ToolEntity.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static ParsedAgent agent(String slug, Map<String, Map<String, Object>> toolsMap, Map<String, Map<String, Object>> subagents) {
        return new ParsedAgent(UUID.randomUUID().toString(), "agents/" + slug + "/agent.yaml", "blob-" + slug, slug, slug, null, null, null,
                null, null, null, null, null, null, toolsMap, Map.of(), subagents, Boolean.FALSE);
    }

    @Test
    void agentsAreUpsertedAfterToolsAndRelationsReconciledAgainOnceAllAgentsExist() {
        ParsedTool tool = new ParsedTool(UUID.randomUUID().toString(), "tools/lookup/tool.yaml", "b", "lookup", "Look up",
                ToolKind.HTTP, Map.of(), Map.of(), Map.of(), null);
        // "desk" sorts first but names "billing" as a subagent — billing only exists after its own upsert.
        ParsedAgent desk = agent("desk", Map.of("lookup", Map.of()), Map.of("billing", Map.of("can_delegate", true)));
        ParsedAgent billing = agent("billing", Map.of(), Map.of());

        List<String> errors = service.upsertAll(ENV, List.<ParsedEntity>of(desk, tool, billing), "sha-1");

        org.junit.jupiter.api.Assertions.assertTrue(errors.isEmpty(), errors.toString());
        InOrder order = inOrder(tools, agents);
        order.verify(tools).save(any(ToolEntity.class));
        order.verify(agents).save(any(AgentEntity.class));
        // Once while upserting, once more in the reconcile pass.
        verify(relations, times(2)).apply(eq(stored.get("desk")), eq(desk.tools()), eq(desk.knowledgeBases()),
                eq(desk.subagents()), eq(Boolean.FALSE));
    }

    @Test
    void undeclaredRelationsArePassedAsNullSoStoredRowsAreKept() {
        // A legacy file with empty lists: relations undeclared.
        ParsedAgent legacy = new ParsedAgent(UUID.randomUUID().toString(), "agents/desk/agent.yaml", "b", "desk", "Desk",
                null, null, null, List.of(), List.of(), List.of(), null, null, null, null, null, null, null);

        service.upsert(ENV, legacy, "sha-1");

        verify(relations).apply(any(AgentEntity.class), isNull(), isNull(), isNull(), isNull());
    }
}
