package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.knowledge.RetrievalSettingsResolver;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read/write service over {@code agent_knowledge_base_links} for a single agent. Writes go through
 * the agent's change path ({@code AgentRelationsWriter#proposeAgentRelationsChange}; agent.yaml
 * {@code knowledge_bases:}, slug-keyed with each link's retrieval override). History: the real,
 * previously-missing counterpart to {@link AgentToolGrantService} for {@code
 * agent_tool_grants}. The gap: an agent's {@code knowledgeBaseRefs} (passed to {@code
 * POST/PUT .../agents}) is written into {@code agent.yaml}'s {@code knowledge_bases:} list, but —
 * exactly like a tool grant, per {@link AgentToolGrantService}'s own javadoc — nothing in
 * {@code GitSyncEventHandler.upsertAgent} ever materializes that YAML list into this join table,
 * for either provider (GitHub webhook resync included). {@code TurnContextAssembler
 * .buildAssemblyRequest} and {@code AgentGraphQueryService} both read {@code
 * agent_knowledge_base_links} directly, so without a real write path an agent could never actually
 * retrieve from a knowledge base no matter what {@code knowledgeBaseRefs} said — this service (and
 * {@code AgentKnowledgeBaseLinkController}) is that write path, mirroring {@link
 * AgentToolGrantService}'s exact replace-the-full-set pattern. An environment has at most one
 * knowledge base (see {@code KnowledgeBaseDefinitionWriter}'s one-per-environment enforcement), so
 * {@link #listLinkCandidates} is trivially 0 or 1 entries in practice, kept list-shaped anyway for
 * symmetry with the tool-grant UI/API and in case that constraint ever loosens.
 */
@Service
public class AgentKnowledgeBaseLinkService {

    private final AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository;
    private final AgentRepository agentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final RerankerConnectionRepository rerankerConnectionRepository;
    private final GitChangeProposalService changeProposals;

    public AgentKnowledgeBaseLinkService(
            AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository,
            AgentRepository agentRepository,
            KnowledgeBaseRepository knowledgeBaseRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AuditService auditService,
            ObjectMapper objectMapper,
            RerankerConnectionRepository rerankerConnectionRepository,
            GitChangeProposalService changeProposals) {
        this.changeProposals = changeProposals;
        this.rerankerConnectionRepository = rerankerConnectionRepository;
        this.agentKnowledgeBaseLinkRepository = agentKnowledgeBaseLinkRepository;
        this.agentRepository = agentRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** {@code retrievalConfig} is this link's own {@code agent_knowledge_base_links.retrieval_config} JSONB, never {@code null} on the wire (empty object when unset). */
    public record KnowledgeBaseLinkSummary(UUID id, String slug, JsonNode retrievalConfig, JsonNode retrievalOverride) {
    }

    /** One entry of a full-replace {@link #replaceLinks} call — a knowledge base id plus this link's own retrieval config. */
    /**
     * {@code retrievalOverride}: per-agent {@code {topK?, rerankerId? (uuid | "none"), rerankTopN?}},
     * null = inherit the KB's retrieval settings (docs/integrations-contract.md).
     */
    public record LinkInput(UUID knowledgeBaseId, JsonNode retrievalConfig, JsonNode retrievalOverride) {
    }

    private AgentEntity requireAgent(UUID agentId) {
        return agentRepository.findById(agentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
    }

    private UUID[] resolveAuditScope(UUID environmentId) {
        if (environmentId == null) {
            return new UUID[] {null, null, null};
        }
        return environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId(), environmentId})
                .orElse(new UUID[] {null, null, environmentId});
    }

    private KnowledgeBaseLinkSummary toSummary(KnowledgeBaseEntity kb, JsonNode retrievalConfig) {
        return toSummary(kb, retrievalConfig, null);
    }

    private KnowledgeBaseLinkSummary toSummary(KnowledgeBaseEntity kb, JsonNode retrievalConfig, JsonNode retrievalOverride) {
        JsonNode config = retrievalConfig != null ? retrievalConfig : objectMapper.createObjectNode();
        JsonNode override = retrievalOverride == null || retrievalOverride.isNull() ? null : retrievalOverride;
        return new KnowledgeBaseLinkSummary(kb.getId(), kb.getSlug(), config, override);
    }

    /** The knowledge bases currently linked to {@code agentId}, each with its own link's retrieval config unpacked. */
    public List<KnowledgeBaseLinkSummary> listLinkedKnowledgeBases(UUID agentId) {
        requireAgent(agentId);
        List<AgentKnowledgeBaseLinkEntity> links = agentKnowledgeBaseLinkRepository.findById_AgentId(agentId);
        if (links.isEmpty()) {
            return List.of();
        }
        Map<UUID, JsonNode> configByKbId = new HashMap<>();
        Map<UUID, JsonNode> overrideByKbId = new HashMap<>();
        links.forEach(link -> {
            configByKbId.put(link.getId().getKnowledgeBaseId(), link.getRetrievalConfig());
            overrideByKbId.put(link.getId().getKnowledgeBaseId(), link.getRetrievalOverride());
        });
        Map<UUID, KnowledgeBaseEntity> kbsById = knowledgeBaseRepository.findAllById(configByKbId.keySet()).stream()
                .collect(Collectors.toMap(KnowledgeBaseEntity::getId, kb -> kb));
        return configByKbId.entrySet().stream()
                .filter(entry -> kbsById.containsKey(entry.getKey()))
                .map(entry -> toSummary(kbsById.get(entry.getKey()), entry.getValue(), overrideByKbId.get(entry.getKey())))
                .toList();
    }

    /** Knowledge bases in {@code agentId}'s own environment not yet linked to it — addable candidates. */
    public List<KnowledgeBaseLinkSummary> listLinkCandidates(UUID agentId) {
        AgentEntity agent = requireAgent(agentId);
        Set<UUID> linkedKbIds = agentKnowledgeBaseLinkRepository.findById_AgentId(agentId).stream()
                .map(link -> link.getId().getKnowledgeBaseId())
                .collect(Collectors.toSet());
        return knowledgeBaseRepository.findByEnvironmentId(agent.getEnvironmentId()).stream()
                .filter(kb -> !linkedKbIds.contains(kb.getId()))
                .map(kb -> toSummary(kb, null))
                .toList();
    }

    /**
     * Replaces {@code agentId}'s full set of linked knowledge bases with exactly the ones named in
     * {@code links} — same full-replace-on-save semantics as {@link
     * AgentToolGrantService#replaceGrants}.
     */
    @Transactional
    public RelationWriteResult<List<KnowledgeBaseLinkSummary>> replaceLinks(
            UUID agentId, List<LinkInput> links, String actorPrincipal) {
        AgentEntity agent = requireAgent(agentId);
        List<LinkInput> requested = links == null ? List.of() : links;
        Set<UUID> requestedKbIds = requested.stream().map(LinkInput::knowledgeBaseId).collect(Collectors.toSet());
        List<KnowledgeBaseEntity> kbs = knowledgeBaseRepository.findAllById(requestedKbIds);
        if (kbs.size() != requestedKbIds.size()) {
            throw new IllegalArgumentException("One or more knowledge base ids do not exist: " + requestedKbIds);
        }
        boolean sameEnvironment = kbs.stream().allMatch(kb -> kb.getEnvironmentId().equals(agent.getEnvironmentId()));
        if (!sameEnvironment) {
            throw new IllegalArgumentException("Knowledge bases must belong to the same environment as the agent");
        }
        Map<UUID, KnowledgeBaseEntity> kbsById = kbs.stream().collect(Collectors.toMap(KnowledgeBaseEntity::getId, kb -> kb));
        UUID projectId = environmentRepository.findById(agent.getEnvironmentId()).map(EnvironmentEntity::getProjectId).orElse(null);
        Map<UUID, JsonNode> overrides = new HashMap<>();
        for (LinkInput link : requested) {
            JsonNode normalized = RetrievalSettingsResolver.normalizeAgentOverride(
                    link.retrievalOverride(),
                    id -> projectId != null && rerankerConnectionRepository.findById(id)
                            .map(r -> r.getProjectId().equals(projectId)).orElse(false));
            if (normalized != null) {
                overrides.put(link.knowledgeBaseId(), normalized);
            }
        }

        // Written through the agent's change path (agent.yaml `knowledge_bases:` in git, rows when gitless).
        Map<String, Map<String, Object>> desired = new TreeMap<>();
        for (LinkInput link : requested) {
            Map<String, Object> entry = new LinkedHashMap<>();
            Map<String, Object> override = RetrievalSettingsResolver.overrideToYaml(
                    overrides.get(link.knowledgeBaseId()),
                    id -> rerankerConnectionRepository.findById(id).map(r -> r.getSlug()).orElse(null));
            if (!override.isEmpty()) {
                entry.put("retrieval_override", override);
            }
            if (link.retrievalConfig() != null && link.retrievalConfig().isObject() && !link.retrievalConfig().isEmpty()) {
                entry.put("retrieval_config", objectMapper.convertValue(link.retrievalConfig(), LinkedHashMap.class));
            }
            desired.put(kbsById.get(link.knowledgeBaseId()).getSlug(), entry);
        }
        var current = changeProposals.currentRelations(agent.getEnvironmentId(), agentId);
        var change = changeProposals.proposeAgentRelationsChange(
                agent.getEnvironmentId(), agentId, current.withKnowledgeBases(desired), actorPrincipal);

        List<KnowledgeBaseLinkSummary> result = requested.stream()
                .map(link -> toSummary(kbsById.get(link.knowledgeBaseId()), link.retrievalConfig(), overrides.get(link.knowledgeBaseId())))
                .toList();
        if (!(change instanceof ChangeProposalResult.StaleBase)) {
            UUID[] scope = resolveAuditScope(agent.getEnvironmentId());
            auditService.record(ActorType.USER, actorPrincipal, "REPLACE", "AgentKnowledgeBaseLinks", agentId,
                    null, objectMapper.valueToTree(Map.of("knowledgeBaseIds", requestedKbIds)), null, null,
                    scope[0], scope[1], scope[2]);
        }
        return new RelationWriteResult<>(result, change);
    }
}
