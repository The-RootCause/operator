package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.NotFound;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.agent.AgentQueryService;
import com.platform.application.agent.AgentReachabilityQueryService;
import com.platform.domain.Agent;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thin controller over {@link AgentQueryService}/{@link GitChangeProposalService}. The
 * {@code PUT .../changes} endpoint's method and payload shape (including {@code baseCommitSha} as
 * the field name for what {@code GitWriteService} treats as a blob sha — see
 * {@link GitChangeProposalService}'s javadoc) match the frontend's contract, not the
 * "POST .../changes" this module's own task brief first assumed.
 *
 * <p><b>Delete</b> ({@code DELETE .../agents/{agentId}}) rejects deleting an environment's
 * designated main ("Oracle") agent ({@code EnvironmentEntity.mainAgentId}) — Oracle is
 * non-deletable by design, enforced first thing inside {@code AgentDefinitionWriter#deleteAgent}
 * (see that method's own javadoc, and {@code proposeAgentChange}'s rename guard /
 * {@code EnvironmentService.setMainAgent}'s clear guard for the other two Oracle invariants).
 * Deleting a non-Oracle agent cascades (DB-level {@code ON DELETE CASCADE}) to its entire
 * conversation history — {@link #conversationCount} is the precheck a confirm dialog should call
 * first to surface that count to the user before they commit.
 */
@RestController
public class AgentController {

    private final AgentQueryService agentQueryService;
    private final GitChangeProposalService gitChangeProposalService;
    private final AgentReachabilityQueryService agentReachabilityQueryService;

    public AgentController(
            AgentQueryService agentQueryService, GitChangeProposalService gitChangeProposalService,
            AgentReachabilityQueryService agentReachabilityQueryService) {
        this.agentQueryService = agentQueryService;
        this.gitChangeProposalService = gitChangeProposalService;
        this.agentReachabilityQueryService = agentReachabilityQueryService;
    }

    @GetMapping("/api/v1/environments/{envId}/agents")
    public List<Agent> list(@PathVariable UUID envId) {
        return agentQueryService.listByEnvironment(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}")
    public ResponseEntity<Agent> get(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentQueryService.get(envId, agentId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Agent", agentId));
    }

    /**
     * The delete precheck: how many conversations deleting this agent would cascade-delete (see
     * {@code AgentDefinitionWriter#deleteAgent}'s cascade note). A confirm dialog calls this
     * before the user commits to the delete, not as part of the delete call itself.
     */
    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/conversation-count")
    public ResponseEntity<Map<String, Object>> conversationCount(@PathVariable UUID envId, @PathVariable UUID agentId) {
        if (agentQueryService.get(envId, agentId).isEmpty()) {
            throw NotFound.of("Agent", agentId);
        }
        return ResponseEntity.ok(Map.of("conversationCount", agentQueryService.countAgentConversations(agentId)));
    }

    /**
     * The delete safety check: is this agent still reachable from Oracle through the live
     * delegation graph ({@code agent_subagent_edges}, parent→child)? A blocking check, not just an
     * informational one — the frontend gates the actual delete action on {@code reachable} being
     * {@code false}. {@code path} is Oracle→...→this agent (shortest, via BFS), {@code null} when
     * unreachable. See {@link AgentReachabilityQueryService} for the shared BFS this and
     * {@link ToolController#reachability} both call into.
     */
    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/reachability")
    public AgentReachabilityQueryService.AgentReachability reachability(
            @PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentReachabilityQueryService.getAgentReachability(envId, agentId);
    }

    /** {@code runtime}: validated {@code AgentRuntimeOptions} (docs/agent-routing.md), optional. */
    public record NewAgentRequest(
            String name,
            String description,
            String instructionsText,
            String modelConfigRef,
            List<String> toolRefs,
            List<String> knowledgeBaseRefs,
            String sharedInstructionsText,
            String guardrailsText,
            JsonNode runtime) {
    }

    @PostMapping("/api/v1/environments/{envId}/agents")
    public ResponseEntity<Map<String, Object>> create(
            @PathVariable UUID envId, @RequestBody NewAgentRequest request, Authentication authentication) {
        var result = gitChangeProposalService.proposeNewAgent(
                envId,
                new GitChangeProposalService.NewAgentInput(
                        request.name(), request.description(), request.instructionsText(),
                        request.modelConfigRef(), request.toolRefs(), request.knowledgeBaseRefs(),
                        request.sharedInstructionsText(), request.guardrailsText(), request.runtime()),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toCreateResponseEntity(result);
    }

    /**
     * {@code sharedInstructionsText}/{@code guardrailsText}: omitted keeps, {@code ""} clears.
     * {@code runtime}: omitted keeps, {@code null} or {@code {}} clears, otherwise validated (400
     * {@code field: "runtime.<path>"}).
     */
    public record AgentChangeRequest(
            String name,
            String description,
            String instructionsText,
            String modelConfigRef,
            List<String> toolRefs,
            List<String> knowledgeBaseRefs,
            String baseCommitSha,
            String sharedInstructionsText,
            String guardrailsText,
            JsonNode runtime) {
    }

    @PutMapping("/api/v1/environments/{envId}/agents/{agentId}/changes")
    public ResponseEntity<Map<String, Object>> proposeChange(
            @PathVariable UUID envId, @PathVariable UUID agentId,
            @RequestBody AgentChangeRequest request, Authentication authentication) {
        ChangeProposalResult result = gitChangeProposalService.proposeAgentChange(
                envId, agentId,
                new GitChangeProposalService.AgentChangeInput(
                        request.name(), request.description(), request.instructionsText(),
                        request.modelConfigRef(), request.toolRefs(), request.knowledgeBaseRefs(),
                        request.sharedInstructionsText(), request.guardrailsText(), request.runtime()),
                request.baseCommitSha(),
                AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }

    /**
     * Deletes the agent: a real git commit removing {@code agents/<slug>/agent.yaml} (direct commit
     * or, in a protected environment, a pull request proposing the removal — see
     * {@code AgentDefinitionWriter#deleteAgent}), then the Postgres row. Same three-way response
     * mapping as {@link #proposeChange}/{@link ToolController#delete}
     * ({@link ChangeProposalResponses#toResponseEntity}): 200 for a direct commit, 202 for a pending
     * PR, 409 {@code STALE_BASE} if the file changed underneath the caller. 400 if {@code agentId}
     * is this environment's main (Oracle) agent.
     */
    @DeleteMapping("/api/v1/environments/{envId}/agents/{agentId}")
    public ResponseEntity<Map<String, Object>> delete(
            @PathVariable UUID envId, @PathVariable UUID agentId, Authentication authentication) {
        ChangeProposalResult result = gitChangeProposalService.deleteAgent(
                envId, agentId, AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toResponseEntity(result);
    }
}
