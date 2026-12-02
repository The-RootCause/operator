package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.knowledge.RetrievalSettingsResolver;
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
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedSubagentRef;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Converts an agent's relations between the database (join tables + {@code allow_human_handoff})
 * and their git-canonical, slug-keyed {@link AgentRelations} form — the one place both directions
 * live, so {@code agent.yaml} serialization ({@code AgentDefinitionWriter}) and git sync
 * reconciliation ({@code ConfigEntityUpsertService}) can't drift.
 *
 * <p>References resolve <b>inside the agent's own environment</b>: a key is a slug, or (legacy,
 * hand-written files) a UUID of a row in that environment. Unresolvable references are skipped and
 * reported, never fatal — a branch may reference something that only arrives with a later file.
 */
@Service
public class AgentRelationsService {

    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final AgentToolGrantRepository grantRepository;
    private final AgentKnowledgeBaseLinkRepository linkRepository;
    private final AgentSubagentEdgeRepository edgeRepository;
    private final EnvironmentRepository environmentRepository;
    private final RerankerConnectionRepository rerankerRepository;
    private final ObjectMapper objectMapper;

    public AgentRelationsService(AgentRepository agentRepository, ToolRepository toolRepository,
                                 KnowledgeBaseRepository knowledgeBaseRepository, AgentToolGrantRepository grantRepository,
                                 AgentKnowledgeBaseLinkRepository linkRepository, AgentSubagentEdgeRepository edgeRepository,
                                 EnvironmentRepository environmentRepository, RerankerConnectionRepository rerankerRepository,
                                 ObjectMapper objectMapper) {
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.grantRepository = grantRepository;
        this.linkRepository = linkRepository;
        this.edgeRepository = edgeRepository;
        this.environmentRepository = environmentRepository;
        this.rerankerRepository = rerankerRepository;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ DB → canonical

    /** The agent's stored relations in canonical form ({@link AgentRelations#EMPTY} for an unsaved agent). */
    public AgentRelations read(AgentEntity agent) {
        if (agent.getId() == null) {
            return AgentRelations.EMPTY.withAllowHumanHandoff(agent.isAllowHumanHandoff());
        }
        Map<String, Map<String, Object>> tools = new TreeMap<>();
        for (AgentToolGrantEntity grant : grantRepository.findById_AgentId(agent.getId())) {
            toolRepository.findById(grant.getId().getToolId()).ifPresent(tool -> tools.put(tool.getSlug(), toMap(grant.getConstraints())));
        }
        Map<String, Map<String, Object>> kbs = new TreeMap<>();
        for (AgentKnowledgeBaseLinkEntity link : linkRepository.findById_AgentId(agent.getId())) {
            knowledgeBaseRepository.findById(link.getId().getKnowledgeBaseId()).ifPresent(kb -> {
                Map<String, Object> entry = new LinkedHashMap<>();
                Map<String, Object> override = RetrievalSettingsResolver.overrideToYaml(link.getRetrievalOverride(),
                        id -> rerankerRepository.findById(id).map(RerankerConnectionEntity::getSlug).orElse(null));
                if (!override.isEmpty()) {
                    entry.put("retrieval_override", override);
                }
                Map<String, Object> config = toMap(link.getRetrievalConfig());
                if (!config.isEmpty()) {
                    entry.put("retrieval_config", config);
                }
                kbs.put(kb.getSlug(), entry);
            });
        }
        Map<String, Map<String, Object>> subagents = new TreeMap<>();
        for (AgentSubagentEdgeEntity edge : edgeRepository.findById_ParentAgentId(agent.getId())) {
            agentRepository.findById(edge.getId().getChildAgentId()).ifPresent(child -> subagents.put(child.getSlug(),
                    ParsedAgent.subagentEntry(new ParsedSubagentRef(child.getSlug(), edge.isCanDelegate(), edge.isCanReadOutput(),
                            edge.isVisible(), edge.getMode(), edge.getEntryCondition(), edge.getExitCondition()))));
        }
        return new AgentRelations(tools, kbs, subagents, agent.isAllowHumanHandoff());
    }

    // ------------------------------------------------------------------ canonical → DB

    /** Applies every relation of {@code relations} (authoritative). */
    public List<String> apply(AgentEntity agent, AgentRelations relations) {
        return apply(agent, relations.tools(), relations.knowledgeBases(), relations.subagents(), relations.allowHumanHandoff());
    }

    /**
     * Reconciles the agent's stored relations with the given canonical maps. A {@code null} argument
     * is "undeclared" and leaves that relation untouched. Rows not named are removed, named ones are
     * added or updated. {@code allowHumanHandoff} is set on (and saved with) the agent entity.
     *
     * @return human-readable descriptions of references that could not be resolved (skipped)
     */
    public List<String> apply(AgentEntity agent, Map<String, Map<String, Object>> tools,
                              Map<String, Map<String, Object>> knowledgeBases,
                              Map<String, Map<String, Object>> subagents, Boolean allowHumanHandoff) {
        List<String> unresolved = new ArrayList<>();
        UUID agentId = agent.getId();
        UUID environmentId = agent.getEnvironmentId();
        if (tools != null) {
            List<AgentToolGrantEntity> desired = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            tools.forEach((ref, constraints) -> resolveTool(environmentId, ref).ifPresentOrElse(tool -> {
                if (seen.add(tool.getId())) {
                    desired.add(AgentToolGrantEntity.builder()
                            .id(new AgentToolGrantId(agentId, tool.getId()))
                            .constraints(toJsonOrNull(constraints))
                            .build());
                }
            }, () -> unresolved.add("tool '" + ref + "'")));
            List<AgentToolGrantEntity> stale = grantRepository.findById_AgentId(agentId).stream()
                    .filter(g -> !seen.contains(g.getId().getToolId())).toList();
            grantRepository.deleteAll(stale);
            grantRepository.saveAll(desired);
        }
        if (knowledgeBases != null) {
            UUID projectId = environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId).orElse(null);
            List<AgentKnowledgeBaseLinkEntity> desired = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            knowledgeBases.forEach((ref, entry) -> resolveKnowledgeBase(environmentId, ref).ifPresentOrElse(kb -> {
                if (!seen.add(kb.getId())) {
                    return;
                }
                Map<String, Object> e = entry == null ? Map.of() : entry;
                Map<String, Object> overrideYaml = mapAt(e, "retrieval_override", "retrievalOverride");
                JsonNode override = RetrievalSettingsResolver.overrideFromYaml(overrideYaml,
                        slug -> projectId == null ? null : rerankerRepository.findByProjectIdAndSlug(projectId, slug)
                                .map(RerankerConnectionEntity::getId).orElse(null),
                        slug -> unresolved.add("reranker '" + slug + "' (knowledge base '" + ref + "')"));
                desired.add(AgentKnowledgeBaseLinkEntity.builder()
                        .id(new AgentKnowledgeBaseLinkId(agentId, kb.getId()))
                        .retrievalConfig(toJsonOrNull(mapAt(e, "retrieval_config", "retrievalConfig")))
                        .retrievalOverride(override)
                        .build());
            }, () -> unresolved.add("knowledge base '" + ref + "'")));
            List<AgentKnowledgeBaseLinkEntity> stale = linkRepository.findById_AgentId(agentId).stream()
                    .filter(l -> !seen.contains(l.getId().getKnowledgeBaseId())).toList();
            linkRepository.deleteAll(stale);
            linkRepository.saveAll(desired);
        }
        if (subagents != null) {
            List<AgentSubagentEdgeEntity> desired = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            subagents.forEach((ref, entry) -> resolveAgent(environmentId, ref).ifPresentOrElse(child -> {
                if (child.getId().equals(agentId) || !seen.add(child.getId())) {
                    return;
                }
                ParsedSubagentRef edge = ParsedAgent.subagentRef(ref, entry);
                desired.add(new AgentSubagentEdgeEntity(new AgentSubagentEdgeId(agentId, child.getId()),
                        edge.canDelegate(), edge.canReadOutput(), edge.isVisible(), edge.entryCondition(),
                        edge.exitCondition(), edge.mode() == null ? "DELEGATE" : edge.mode()));
            }, () -> unresolved.add("subagent '" + ref + "'")));
            List<AgentSubagentEdgeEntity> stale = edgeRepository.findById_ParentAgentId(agentId).stream()
                    .filter(e -> !seen.contains(e.getId().getChildAgentId())).toList();
            edgeRepository.deleteAll(stale);
            edgeRepository.saveAll(desired);
        }
        if (allowHumanHandoff != null && agent.isAllowHumanHandoff() != allowHumanHandoff) {
            agent.setAllowHumanHandoff(allowHumanHandoff);
            agentRepository.save(agent);
        }
        return unresolved;
    }

    /**
     * {@code current} with its tool / knowledge-base sets replaced by the given refs (slug or id in
     * {@code environmentId}); {@code null} keeps that set. Settings of entries kept by slug survive.
     * An unknown ref is a 400.
     */
    public AgentRelations withRefs(UUID environmentId, AgentRelations current, List<String> toolRefs, List<String> kbRefs) {
        AgentRelations out = current;
        if (toolRefs != null) {
            Map<String, Map<String, Object>> tools = new TreeMap<>();
            for (String ref : toolRefs) {
                String slug = resolveTool(environmentId, ref).map(ToolEntity::getSlug)
                        .orElseThrow(() -> new IllegalArgumentException("toolRefs: unknown tool '" + ref + "' in this environment"));
                tools.put(slug, current.tools().getOrDefault(slug, new LinkedHashMap<>()));
            }
            out = out.withTools(tools);
        }
        if (kbRefs != null) {
            Map<String, Map<String, Object>> kbs = new TreeMap<>();
            for (String ref : kbRefs) {
                String slug = resolveKnowledgeBase(environmentId, ref).map(KnowledgeBaseEntity::getSlug)
                        .orElseThrow(() -> new IllegalArgumentException("knowledgeBaseRefs: unknown knowledge base '" + ref + "' in this environment"));
                kbs.put(slug, current.knowledgeBases().getOrDefault(slug, new LinkedHashMap<>()));
            }
            out = out.withKnowledgeBases(kbs);
        }
        return out;
    }

    // ------------------------------------------------------------------ resolution

    private Optional<ToolEntity> resolveTool(UUID environmentId, String ref) {
        UUID id = uuidOrNull(ref);
        if (id != null) {
            return toolRepository.findById(id).filter(t -> t.getEnvironmentId().equals(environmentId));
        }
        return toolRepository.findByEnvironmentIdAndSlug(environmentId, ref);
    }

    private Optional<KnowledgeBaseEntity> resolveKnowledgeBase(UUID environmentId, String ref) {
        UUID id = uuidOrNull(ref);
        if (id != null) {
            return knowledgeBaseRepository.findById(id).filter(k -> k.getEnvironmentId().equals(environmentId));
        }
        return knowledgeBaseRepository.findByEnvironmentIdAndSlug(environmentId, ref);
    }

    private Optional<AgentEntity> resolveAgent(UUID environmentId, String ref) {
        UUID id = uuidOrNull(ref);
        if (id != null) {
            return agentRepository.findById(id).filter(a -> a.getEnvironmentId().equals(environmentId));
        }
        return agentRepository.findByEnvironmentIdAndSlug(environmentId, ref);
    }

    private static UUID uuidOrNull(String ref) {
        if (ref == null) {
            return null;
        }
        try {
            return UUID.fromString(ref.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject() || node.isEmpty()) {
            return new LinkedHashMap<>();
        }
        return objectMapper.convertValue(node, LinkedHashMap.class);
    }

    private JsonNode toJsonOrNull(Map<String, Object> map) {
        return map == null || map.isEmpty() ? null : objectMapper.valueToTree(map);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapAt(Map<String, Object> entry, String snake, String camel) {
        Object v = entry.containsKey(snake) ? entry.get(snake) : entry.get(camel);
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }
}
