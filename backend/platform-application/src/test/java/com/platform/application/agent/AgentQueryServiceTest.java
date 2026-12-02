package com.platform.application.agent;

import com.platform.domain.Agent;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Agent reads: the parent is derived from the edges table and every stored field survives, incl. the pending PR marker. */
class AgentQueryServiceTest {

    private static final UUID ENV_ID = UUID.randomUUID();
    private static final String PR_URL = "https://git.example.test/acme/agents/pull/7";

    private AgentRepository agents;
    private AgentSubagentEdgeRepository edges;
    private AgentQueryService service;

    @BeforeEach
    void setUp() {
        agents = mock(AgentRepository.class);
        edges = mock(AgentSubagentEdgeRepository.class);
        service = new AgentQueryService(agents, new AgentMapper() { }, edges, mock(ConversationRepository.class));
    }

    @Test
    void getKeepsThePendingPrUrlAndDerivesTheParent() {
        AgentEntity parent = agent("router", null);
        AgentEntity child = agent("billing", PR_URL);
        when(agents.findById(child.getId())).thenReturn(Optional.of(child));
        when(edges.findById_ChildAgentId(child.getId())).thenReturn(List.of(edge(parent.getId(), child.getId())));

        Agent read = service.get(ENV_ID, child.getId()).orElseThrow();

        assertThat(read.pendingPrUrl()).isEqualTo(PR_URL);
        assertThat(read.parentAgentId()).isEqualTo(parent.getId());
    }

    @Test
    void listKeepsThePendingPrUrl() {
        AgentEntity pending = agent("billing", PR_URL);
        AgentEntity clean = agent("router", null);
        when(agents.findByEnvironmentId(ENV_ID)).thenReturn(List.of(pending, clean));
        when(edges.findById_ChildAgentIdIn(anyList())).thenReturn(List.of());

        List<Agent> read = service.listByEnvironment(ENV_ID);

        assertThat(read).extracting(Agent::slug, Agent::pendingPrUrl)
                .containsExactly(tuple("billing", PR_URL),
                        tuple("router", null));
    }

    private static AgentEntity agent(String slug, String pendingPrUrl) {
        AgentEntity entity = AgentEntity.builder()
                .id(UUID.randomUUID())
                .environmentId(ENV_ID)
                .slug(slug)
                .name(slug)
                .filePath("agents/" + slug + "/agent.yaml")
                .build();
        entity.setPendingPrUrl(pendingPrUrl);
        return entity;
    }

    private static AgentSubagentEdgeEntity edge(UUID parentId, UUID childId) {
        AgentSubagentEdgeEntity edge = new AgentSubagentEdgeEntity();
        edge.setId(new AgentSubagentEdgeId(parentId, childId));
        return edge;
    }
}
