package com.platform.application.agent;

import com.platform.application.agent.AgentGraphQueryService.AgentGraph;
import com.platform.application.agent.AgentGraphQueryService.SubagentNode;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The x-ray graph carries each subagent edge's routing mode, so the UI can tell Transfer from Delegate. */
class AgentGraphQueryServiceTest {

    private static final UUID ENV_ID = UUID.randomUUID();

    private static AgentEntity agent(UUID id, String slug) {
        return AgentEntity.builder()
                .id(id).environmentId(ENV_ID).slug(slug).filePath("agents/" + slug + "/agent.yaml")
                .name(slug).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    @Test
    void subagentNodesCarryTheEdgeMode() {
        AgentRepository agents = mock(AgentRepository.class);
        AgentToolGrantRepository grants = mock(AgentToolGrantRepository.class);
        AgentKnowledgeBaseLinkRepository links = mock(AgentKnowledgeBaseLinkRepository.class);
        AgentSubagentEdgeRepository edges = mock(AgentSubagentEdgeRepository.class);
        AgentGraphQueryService service = new AgentGraphQueryService(
                agents, grants, mock(ToolRepository.class), links, mock(KnowledgeBaseRepository.class), edges);

        UUID rootId = UUID.randomUUID();
        UUID delegateId = UUID.randomUUID();
        UUID transferId = UUID.randomUUID();
        when(agents.findById(rootId)).thenReturn(Optional.of(agent(rootId, "root")));
        when(agents.findById(delegateId)).thenReturn(Optional.of(agent(delegateId, "helper")));
        when(agents.findById(transferId)).thenReturn(Optional.of(agent(transferId, "billing")));
        when(grants.findById_AgentId(rootId)).thenReturn(List.of());
        when(links.findById_AgentId(rootId)).thenReturn(List.of());
        when(edges.findById_ParentAgentId(rootId)).thenReturn(List.of(
                AgentSubagentEdgeEntity.builder().id(new AgentSubagentEdgeId(rootId, delegateId))
                        .canDelegate(true).canReadOutput(true).isVisible(true).build(),
                AgentSubagentEdgeEntity.builder().id(new AgentSubagentEdgeId(rootId, transferId))
                        .canDelegate(true).canReadOutput(false).isVisible(true).mode("TRANSFER").build()));

        AgentGraph graph = service.getGraph(rootId);

        Map<String, SubagentNode> bySlug = graph.subagents().stream()
                .collect(Collectors.toMap(SubagentNode::slug, Function.identity()));
        assertEquals("DELEGATE", bySlug.get("helper").mode());
        assertEquals("TRANSFER", bySlug.get("billing").mode());
    }
}
