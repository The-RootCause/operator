package com.platform.application.agent;

import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantId;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Mock-based coverage for the agent-delete/tool-delete "is this reachable from Oracle" safety
 * check's shared BFS. No Spring context / embedded Postgres — same convention as
 * {@code EnvironmentServiceTest}/{@code GitChangeProposalServiceTest}.
 */
class AgentReachabilityQueryServiceTest {

    private EnvironmentRepository environmentRepository;
    private AgentRepository agentRepository;
    private AgentSubagentEdgeRepository agentSubagentEdgeRepository;
    private AgentToolGrantRepository agentToolGrantRepository;
    private AgentReachabilityQueryService service;

    private static final UUID ENV_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        environmentRepository = mock(EnvironmentRepository.class);
        agentRepository = mock(AgentRepository.class);
        agentSubagentEdgeRepository = mock(AgentSubagentEdgeRepository.class);
        agentToolGrantRepository = mock(AgentToolGrantRepository.class);
        service = new AgentReachabilityQueryService(
                environmentRepository, agentRepository, agentSubagentEdgeRepository, agentToolGrantRepository);
    }

    private static AgentEntity agent(UUID id, String slug, String name) {
        return AgentEntity.builder()
                .id(id).environmentId(ENV_ID).slug(slug).filePath("agents/" + slug + "/agent.yaml")
                .name(name).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private static AgentSubagentEdgeEntity edge(UUID parent, UUID child) {
        return AgentSubagentEdgeEntity.builder()
                .id(new AgentSubagentEdgeId(parent, child))
                .canDelegate(true).canReadOutput(true).isVisible(true)
                .build();
    }

    private void withMainAgent(UUID mainAgentId) {
        EnvironmentEntity env = EnvironmentEntity.builder()
                .id(ENV_ID).projectId(UUID.randomUUID()).name("main").branchName("main")
                .isDefault(true).isProtected(false).writeMode(WriteMode.DIRECT).protectionLevel("open")
                .mainAgentId(mainAgentId).createdAt(Instant.now()).build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(env));
    }

    @Test
    void twoHopPathIsFoundAndIsTheShortestOne() {
        UUID oracleId = UUID.randomUUID();
        UUID midId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        AgentEntity oracle = agent(oracleId, "oracle", "Oracle");
        AgentEntity mid = agent(midId, "mid", "Mid");
        AgentEntity target = agent(targetId, "target", "Target");

        withMainAgent(oracleId);
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(oracle));
        when(agentRepository.findById(midId)).thenReturn(Optional.of(mid));
        when(agentRepository.findById(targetId)).thenReturn(Optional.of(target));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(oracleId)).thenReturn(List.of(edge(oracleId, midId)));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(midId)).thenReturn(List.of(edge(midId, targetId)));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(targetId)).thenReturn(List.of());

        AgentReachabilityQueryService.AgentReachability result = service.getAgentReachability(ENV_ID, targetId);

        assertTrue(result.reachable());
        assertEquals(
                List.of(oracleId, midId, targetId),
                result.path().stream().map(AgentReachabilityQueryService.AgentRef::id).toList());
    }

    @Test
    void unreachableAgentReportsFalseWithNoPath() {
        UUID oracleId = UUID.randomUUID();
        UUID orphanId = UUID.randomUUID();
        withMainAgent(oracleId);
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(agent(oracleId, "oracle", "Oracle")));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(oracleId)).thenReturn(List.of());

        AgentReachabilityQueryService.AgentReachability result = service.getAgentReachability(ENV_ID, orphanId);

        assertFalse(result.reachable());
        assertNull(result.path());
    }

    @Test
    void cycleInStoredEdgesTerminatesAndStillFindsShortestPath() {
        // Oracle -> A -> B -> A (cycle back to A). Must not loop forever, and A's recorded path
        // must stay the shortest one (via Oracle directly), not get overwritten by the longer
        // B -> A back-edge.
        UUID oracleId = UUID.randomUUID();
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        withMainAgent(oracleId);
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(agent(oracleId, "oracle", "Oracle")));
        when(agentRepository.findById(aId)).thenReturn(Optional.of(agent(aId, "a", "A")));
        when(agentRepository.findById(bId)).thenReturn(Optional.of(agent(bId, "b", "B")));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(oracleId)).thenReturn(List.of(edge(oracleId, aId)));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(aId)).thenReturn(List.of(edge(aId, bId)));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(bId)).thenReturn(List.of(edge(bId, aId)));

        AgentReachabilityQueryService.AgentReachability aResult = service.getAgentReachability(ENV_ID, aId);
        AgentReachabilityQueryService.AgentReachability bResult = service.getAgentReachability(ENV_ID, bId);

        assertTrue(aResult.reachable());
        assertEquals(List.of(oracleId, aId), aResult.path().stream().map(AgentReachabilityQueryService.AgentRef::id).toList());
        assertTrue(bResult.reachable());
        assertEquals(List.of(oracleId, aId, bId), bResult.path().stream().map(AgentReachabilityQueryService.AgentRef::id).toList());
    }

    @Test
    void toolGrantedOnlyToAnOrphanedAgentIsExcludedFromReachableVia() {
        UUID oracleId = UUID.randomUUID();
        UUID reachableAgentId = UUID.randomUUID();
        UUID orphanAgentId = UUID.randomUUID();
        UUID toolId = UUID.randomUUID();
        withMainAgent(oracleId);
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(agent(oracleId, "oracle", "Oracle")));
        when(agentRepository.findById(reachableAgentId)).thenReturn(Optional.of(agent(reachableAgentId, "reachable", "Reachable")));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(oracleId))
                .thenReturn(List.of(edge(oracleId, reachableAgentId)));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(reachableAgentId)).thenReturn(List.of());

        AgentToolGrantEntity grantOnReachable = AgentToolGrantEntity.builder()
                .id(new AgentToolGrantId(reachableAgentId, toolId)).build();
        AgentToolGrantEntity grantOnOrphan = AgentToolGrantEntity.builder()
                .id(new AgentToolGrantId(orphanAgentId, toolId)).build();
        when(agentToolGrantRepository.findById_ToolId(toolId)).thenReturn(List.of(grantOnReachable, grantOnOrphan));

        AgentReachabilityQueryService.ToolReachability result = service.getToolReachability(ENV_ID, toolId);

        assertEquals(1, result.reachableVia().size());
        assertEquals(reachableAgentId, result.reachableVia().get(0).agent().id());
        assertEquals(
                List.of(oracleId, reachableAgentId),
                result.reachableVia().get(0).path().stream().map(AgentReachabilityQueryService.AgentRef::id).toList());
    }

    @Test
    void toolWithNoGrantsOnAnyReachableAgentReportsEmptyReachableVia() {
        UUID oracleId = UUID.randomUUID();
        UUID toolId = UUID.randomUUID();
        withMainAgent(oracleId);
        when(agentRepository.findById(oracleId)).thenReturn(Optional.of(agent(oracleId, "oracle", "Oracle")));
        when(agentSubagentEdgeRepository.findById_ParentAgentId(oracleId)).thenReturn(List.of());
        when(agentToolGrantRepository.findById_ToolId(toolId)).thenReturn(List.of());

        AgentReachabilityQueryService.ToolReachability result = service.getToolReachability(ENV_ID, toolId);

        assertTrue(result.reachableVia().isEmpty());
    }

    @Test
    void noMainAgentGracefullyReportsUnreachableForAgentAndEmptyForTool() {
        UUID agentId = UUID.randomUUID();
        UUID toolId = UUID.randomUUID();
        withMainAgent(null);

        AgentReachabilityQueryService.AgentReachability agentResult = service.getAgentReachability(ENV_ID, agentId);
        AgentReachabilityQueryService.ToolReachability toolResult = service.getToolReachability(ENV_ID, toolId);

        assertFalse(agentResult.reachable());
        assertNull(agentResult.path());
        assertTrue(toolResult.reachableVia().isEmpty());
    }
}
