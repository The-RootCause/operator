package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.agent.AgentKnowledgeBaseLinkService;
import com.platform.application.agent.AgentKnowledgeBaseLinkService.KnowledgeBaseLinkSummary;
import com.platform.application.agent.AgentKnowledgeBaseLinkService.LinkInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Thin controller over {@link AgentKnowledgeBaseLinkService} — direct CRUD on {@code
 * agent_knowledge_base_links} for a single agent. See that service's javadoc for why this exists:
 * no write path anywhere ever populated this join table (an agent's
 * {@code knowledgeBaseRefs} only ever reached {@code agent.yaml}, never Postgres), which silently
 * made real KB retrieval impossible for every agent regardless of what its definition said. Same
 * URL/shape convention as {@link AgentToolGrantController}, deliberately: nested under
 * {@code /environments/{envId}/agents/{agentId}}, {@code envId} accepted as a pass-through path
 * segment for consistency.
 */
@RestController
public class AgentKnowledgeBaseLinkController {

    private final AgentKnowledgeBaseLinkService agentKnowledgeBaseLinkService;

    public AgentKnowledgeBaseLinkController(AgentKnowledgeBaseLinkService agentKnowledgeBaseLinkService) {
        this.agentKnowledgeBaseLinkService = agentKnowledgeBaseLinkService;
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-links")
    public List<KnowledgeBaseLinkSummary> listLinks(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentKnowledgeBaseLinkService.listLinkedKnowledgeBases(agentId);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-link-candidates")
    public List<KnowledgeBaseLinkSummary> listLinkCandidates(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentKnowledgeBaseLinkService.listLinkCandidates(agentId);
    }

    /** {@code retrievalOverride}: {@code {topK?, rerankerId? (uuid | "none"), rerankTopN?}}, null = inherit the KB's settings. */
    public record KnowledgeBaseLinkRequest(UUID knowledgeBaseId, JsonNode retrievalConfig, JsonNode retrievalOverride) {
    }

    public record ReplaceKnowledgeBaseLinksRequest(List<KnowledgeBaseLinkRequest> links) {
    }

    @PutMapping("/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-links")
    public ResponseEntity<List<KnowledgeBaseLinkSummary>> replaceLinks(
            @PathVariable UUID envId, @PathVariable UUID agentId,
            @RequestBody ReplaceKnowledgeBaseLinksRequest request, Authentication authentication) {
        List<LinkInput> links = (request.links() == null ? List.<KnowledgeBaseLinkRequest>of() : request.links()).stream()
                .map(link -> new LinkInput(link.knowledgeBaseId(), link.retrievalConfig(), link.retrievalOverride()))
                .toList();
        return ChangeProposalResponses.forRelationWrite(agentKnowledgeBaseLinkService.replaceLinks(
                agentId, links, AuthenticatedPrincipals.principalId(authentication)));
    }
}
