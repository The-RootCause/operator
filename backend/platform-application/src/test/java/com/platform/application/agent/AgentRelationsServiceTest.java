package com.platform.application.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkId;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantId;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.RerankerConnectionEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DB ⇄ slug-keyed agent.yaml relations: {@code read} builds the canonical form, {@code apply}
 * reconciles it back (slug or legacy id, inside the agent's environment), and a read → apply
 * round trip reproduces the same rows.
 */
class AgentRelationsServiceTest {

    private static final UUID ENV = UUID.randomUUID();
    private static final UUID OTHER_ENV = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    private AgentRepository agents;
    private ToolRepository tools;
    private KnowledgeBaseRepository kbs;
    private AgentToolGrantRepository grants;
    private AgentKnowledgeBaseLinkRepository links;
    private AgentSubagentEdgeRepository edges;
    private RerankerConnectionRepository rerankers;
    private AgentRelationsService service;
    private final ObjectMapper json = new ObjectMapper();

    private AgentEntity parent;
    private AgentEntity child;
    private ToolEntity lookup;
    private KnowledgeBaseEntity kb;
    private RerankerConnectionEntity reranker;

    @BeforeEach
    void setUp() {
        agents = mock(AgentRepository.class);
        tools = mock(ToolRepository.class);
        kbs = mock(KnowledgeBaseRepository.class);
        grants = mock(AgentToolGrantRepository.class);
        links = mock(AgentKnowledgeBaseLinkRepository.class);
        edges = mock(AgentSubagentEdgeRepository.class);
        rerankers = mock(RerankerConnectionRepository.class);
        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        when(environments.findById(ENV)).thenReturn(Optional.of(EnvironmentEntity.builder().id(ENV).projectId(PROJECT).build()));
        service = new AgentRelationsService(agents, tools, kbs, grants, links, edges, environments, rerankers, json);

        parent = AgentEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("desk").build();
        child = AgentEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("billing").build();
        lookup = ToolEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("lookup-order").build();
        kb = KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("knowledge-base").build();
        reranker = new RerankerConnectionEntity();
        reranker.setId(UUID.randomUUID());
        reranker.setProjectId(PROJECT);
        reranker.setSlug("fast-rerank");
        for (AgentEntity a : List.of(parent, child)) {
            when(agents.findById(a.getId())).thenReturn(Optional.of(a));
            when(agents.findByEnvironmentIdAndSlug(ENV, a.getSlug())).thenReturn(Optional.of(a));
        }
        when(tools.findById(lookup.getId())).thenReturn(Optional.of(lookup));
        when(tools.findByEnvironmentIdAndSlug(ENV, "lookup-order")).thenReturn(Optional.of(lookup));
        when(kbs.findById(kb.getId())).thenReturn(Optional.of(kb));
        when(kbs.findByEnvironmentIdAndSlug(ENV, "knowledge-base")).thenReturn(Optional.of(kb));
        when(rerankers.findById(reranker.getId())).thenReturn(Optional.of(reranker));
        when(rerankers.findByProjectIdAndSlug(PROJECT, "fast-rerank")).thenReturn(Optional.of(reranker));
    }

    private void storeRows() throws Exception {
        when(grants.findById_AgentId(parent.getId())).thenReturn(List.of(AgentToolGrantEntity.builder()
                .id(new AgentToolGrantId(parent.getId(), lookup.getId()))
                .constraints(json.readTree("{\"descriptionOverride\":\"One order\"}")).build()));
        when(links.findById_AgentId(parent.getId())).thenReturn(List.of(AgentKnowledgeBaseLinkEntity.builder()
                .id(new AgentKnowledgeBaseLinkId(parent.getId(), kb.getId()))
                .retrievalOverride(json.readTree("{\"topK\":3,\"rerankerId\":\"" + reranker.getId()
                        + "\",\"minRelevance\":0.4,\"weakHitThreshold\":0.6}")).build()));
        when(edges.findById_ParentAgentId(parent.getId())).thenReturn(List.of(new AgentSubagentEdgeEntity(
                new AgentSubagentEdgeId(parent.getId(), child.getId()), true, false, true, "Invoices", "Done", "TRANSFER")));
        parent.setAllowHumanHandoff(true);
    }

    @Test
    void readBuildsTheSlugKeyedCanonicalForm() throws Exception {
        storeRows();

        AgentRelations r = service.read(parent);

        assertEquals(Map.of("descriptionOverride", "One order"), r.tools().get("lookup-order"));
        assertEquals(Map.of("top_k", 3, "reranker", "fast-rerank", "min_relevance", 0.4, "weak_hit_threshold", 0.6),
                r.knowledgeBases().get("knowledge-base").get("retrieval_override"));
        assertEquals(Map.of("can_delegate", true, "can_read_output", false, "is_visible", true,
                "entry_condition", "Invoices", "exit_condition", "Done", "mode", "TRANSFER"), r.subagents().get("billing"));
        assertTrue(r.allowHumanHandoff());
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyReproducesTheRowsReadFromThem() throws Exception {
        storeRows();
        AgentRelations r = service.read(parent);
        parent.setAllowHumanHandoff(false);

        List<String> unresolved = service.apply(parent, r);

        assertTrue(unresolved.isEmpty(), unresolved.toString());
        ArgumentCaptor<Iterable<AgentToolGrantEntity>> savedGrants = ArgumentCaptor.forClass(Iterable.class);
        verify(grants).saveAll(savedGrants.capture());
        AgentToolGrantEntity grant = savedGrants.getValue().iterator().next();
        assertEquals(lookup.getId(), grant.getId().getToolId());
        assertEquals("One order", grant.getConstraints().get("descriptionOverride").asText());

        ArgumentCaptor<Iterable<AgentKnowledgeBaseLinkEntity>> savedLinks = ArgumentCaptor.forClass(Iterable.class);
        verify(links).saveAll(savedLinks.capture());
        AgentKnowledgeBaseLinkEntity link = savedLinks.getValue().iterator().next();
        assertEquals(json.readTree("{\"topK\":3,\"rerankerId\":\"" + reranker.getId() + "\",\"minRelevance\":0.4,\"weakHitThreshold\":0.6}"),
                link.getRetrievalOverride());

        ArgumentCaptor<Iterable<AgentSubagentEdgeEntity>> savedEdges = ArgumentCaptor.forClass(Iterable.class);
        verify(edges).saveAll(savedEdges.capture());
        AgentSubagentEdgeEntity edge = savedEdges.getValue().iterator().next();
        assertEquals(child.getId(), edge.getId().getChildAgentId());
        assertEquals("TRANSFER", edge.getMode());
        assertEquals("Invoices", edge.getEntryCondition());
        assertFalse(edge.isCanReadOutput());
        assertTrue(parent.isAllowHumanHandoff());
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyResolvesLegacyIdsRemovesStaleRowsAndReportsUnknownRefs() throws Exception {
        storeRows();
        ToolEntity foreign = ToolEntity.builder().id(UUID.randomUUID()).environmentId(OTHER_ENV).slug("x").build();
        when(tools.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        Map<String, Map<String, Object>> desiredTools = new LinkedHashMap<>();
        desiredTools.put(lookup.getId().toString(), new LinkedHashMap<>());     // legacy id → resolves
        desiredTools.put(foreign.getId().toString(), new LinkedHashMap<>());    // another environment → unresolved
        desiredTools.put("missing", new LinkedHashMap<>());                     // unknown slug → unresolved

        List<String> unresolved = service.apply(parent, desiredTools, Map.of(), null, null);

        assertEquals(2, unresolved.size());
        ArgumentCaptor<Iterable<AgentToolGrantEntity>> savedGrants = ArgumentCaptor.forClass(Iterable.class);
        verify(grants).saveAll(savedGrants.capture());
        List<AgentToolGrantEntity> saved = new ArrayList<>();
        savedGrants.getValue().forEach(saved::add);
        assertEquals(1, saved.size());
        // The KB link set was declared empty → the stored link is removed.
        verify(links).deleteAll(anyIterable());
        // Subagents and the handoff switch were undeclared (null) → untouched.
        verify(edges, never()).saveAll(any());
        verify(edges, never()).deleteAll(anyIterable());
        verify(agents, never()).save(any());
    }

    @Test
    void withRefsKeepsSettingsOfRetainedEntriesAndRejectsUnknownRefs() throws Exception {
        storeRows();
        AgentRelations current = service.read(parent);

        AgentRelations next = service.withRefs(ENV, current, List.of(lookup.getId().toString()), null);
        assertEquals(Map.of("descriptionOverride", "One order"), next.tools().get("lookup-order"));
        assertEquals(current.knowledgeBases(), next.knowledgeBases());

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.withRefs(ENV, current, List.of("missing"), null));
    }
}
