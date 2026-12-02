package com.platform.application.compat;

import com.platform.application.chat.ChatEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.clock.ReservedClockKeys;
import com.platform.application.function.FunctionHookService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.state.StateShapeObservationService;
import com.platform.application.traffic.TrafficSplitResolver;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Backs the Voiceflow-compatible {@code POST /state/user/{userId}/interact} endpoint
 * ({@code platform-api}'s {@code VoiceflowCompatConversationController}) - lets an existing
 * Voiceflow customer switch to this platform by changing only their client's base URL, per the
 * real (confirmed-live) general-runtime contract:
 * {@code github.com/voiceflow/api-examples/blob/master/nodeJS/index.js} +
 * {@code docs.voiceflow.com/reference/stateinteract-1}. Deliberately NOT the newer
 * {@code /v1/stable/conversation} contract (different field names throughout - {@code request} vs
 * {@code action}, a bare trace array vs {@code {"traces": [...]}}) - that one is a different,
 * separately-versioned Voiceflow API this pass does not target.
 *
 * <p><b>Where this platform's model differs from Voiceflow's, and how it's resolved here</b>:
 * <ul>
 *   <li><b>Project</b>: Voiceflow's real API keys are implicitly scoped to one project (no
 *       {@code projectID} appears anywhere in this endpoint's contract) - so here too, the
 *       project is resolved from the authenticated runtime API key itself
 *       ({@code RuntimeApiKeyPrincipal.projectId()}, set by the security filter), never from a
 *       request parameter. This also means a key literally cannot address a different project -
 *       there is no field to put one in.
 *   <li><b>Environment ({@code versionID} header)</b>: matched against this platform's
 *       {@code Environment.branchName} (root CLAUDE.md: the per-project-unique human-readable
 *       identifier already playing this exact role, e.g. {@code "main"}). Voiceflow's own
 *       {@code production}/{@code development} aliases carry no special meaning here - whatever
 *       string a customer sends is looked up as a literal branch name. If the header is omitted,
 *       real Voiceflow defaults to its {@code production} alias; this platform has no such fixed
 *       alias (environments are named by git branch), so it instead falls back to the project's
 *       {@code is_default} environment - a deliberate, documented deviation for practicality, not
 *       an attempt at byte-for-byte parity with an alias this platform's data model doesn't have.
 *   <li><b>Agent</b>: Voiceflow assumes one assistant per project; this platform routes every inbound
 *       conversation to the resolved (post-traffic-split) environment's designated main ("Oracle")
 *       agent ({@code EnvironmentEntity.mainAgentId}) - the common case, needing zero client changes.
 *       A legacy environment with no main agent set yet gets one lazily auto-provisioned on this
 *       first real inbound use (see {@code MainAgentProvisioner#getOrCreateMainAgent}) - its old
 *       top-level agents, if any, become orphaned from default routing until manually wired as
 *       Oracle's subagents (a deliberate, forward-only behavior change - no live migration). The
 *       caller may still pass the non-Voiceflow {@code agentId} query-parameter extension to target
 *       a specific agent directly instead (e.g. testing one subagent in isolation).
 *   <li><b>Conversation ({@code userId})</b>: Voiceflow treats conversations as implicit per
 *       {@code (project, environment, user)} - mirrored here as "the most recently created
 *       conversation for this (agentId, userId) pair, auto-created on first use" rather than
 *       requiring the explicit {@code POST /conversations} call this platform's native API uses.
 * </ul>
 *
 * <p><b>{@code state.variables}</b>: Voiceflow's request body carries {@code state: {variables: {...}}}
 * (its "update the user's state" semantics: the given variables are written into the session's state,
 * others are kept). Honoured here for {@code launch} and {@code text}: on the request that creates
 * the session they seed the new conversation's {@code conversation_state} (merged over the
 * environment's declared defaults, exactly like the platform API's start {@code state}); on a
 * request against an existing session they're merged into its state before the turn runs. Same
 * validation as the platform API ({@code ConversationStateService}). The rest of {@code state}
 * (Voiceflow's {@code stack}/{@code storage}) and {@code config} are still accepted and ignored.
 * {@code launch} keeps its existing find-or-create session behavior; it does not reset a session.
 *
 * <p><b>Traffic-split routing</b>: immediately after the {@code versionID}/default-environment
 * resolution above (and always <em>before</em> agent resolution, since a split's target environment
 * can have an entirely different agent roster than the source), the resolved environment id is
 * passed through {@link TrafficSplitResolver#resolveEnvironment} together with this call's
 * {@code userId}. If an enabled {@code environment_traffic_splits} rule exists for the resolved
 * environment, a deterministic (stable-per-user, not per-request-random) percentage of external
 * user ids are transparently rerouted to the rule's target environment for every subsequent step -
 * agent resolution, conversation lookup/creation, and the actual turn. This is the only inbound
 * entrypoint {@link TrafficSplitResolver} is wired into; see {@code ChatExecutionService
 * .startConversation}'s javadoc for why the platform's own internal chat-testing path deliberately
 * does not get the same treatment.
 *
 * <p><b>Action/trace coverage (deliberately partial - see root task brief)</b>: only
 * {@code request.type} {@code "launch"} and {@code "text"} are handled; {@code intent}/
 * {@code event}/{@code action}/{@code file}/{@code no-reply}/{@code end} requests get a clear 400
 * rather than silently misbehaving. Responses only ever emit {@code text}/{@code debug}/
 * {@code end} traces - never {@code speak}/{@code visual}/{@code choice}/{@code cardV2}/
 * {@code carousel}/etc. A tool call or subagent delegation the agent makes mid-turn is surfaced,
 * best-effort, as a {@code debug} trace (Voiceflow has no first-class "tool call" trace type in
 * this generation of the API).
 */
@Service
public class VoiceflowCompatService {

    private final EnvironmentRepository environmentRepository;
    private final AgentRepository agentRepository;
    private final ConversationRepository conversationRepository;
    private final ChatExecutionService chatExecutionService;
    private final TrafficSplitResolver trafficSplitResolver;
    private final GitChangeProposalService gitChangeProposalService;
    private final ConversationStateService conversationStateService;
    private final StateShapeObservationService shapeObservations;
    /** Optional: the opening messages a launch returns. */
    private final ObjectProvider<FunctionHookService> functionHookService;

    public VoiceflowCompatService(
            EnvironmentRepository environmentRepository,
            AgentRepository agentRepository,
            ConversationRepository conversationRepository,
            ChatExecutionService chatExecutionService,
            TrafficSplitResolver trafficSplitResolver,
            GitChangeProposalService gitChangeProposalService,
            ConversationStateService conversationStateService,
            StateShapeObservationService shapeObservations,
            ObjectProvider<FunctionHookService> functionHookService) {
        this.conversationStateService = conversationStateService;
        this.functionHookService = functionHookService;
        this.shapeObservations = shapeObservations;
        this.environmentRepository = environmentRepository;
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.chatExecutionService = chatExecutionService;
        this.trafficSplitResolver = trafficSplitResolver;
        this.gitChangeProposalService = gitChangeProposalService;
    }

    /**
     * @param projectId     resolved from the authenticated runtime API key, never from a request param
     * @param versionId     the {@code versionID} header's value, or {@code null} if omitted
     * @param explicitAgentId the non-Voiceflow {@code agentId} query-param extension, or {@code null}
     * @param userId        Voiceflow's {@code {userId}} path segment - this platform's conversation principal id
     * @param actionType    {@code request.type} from the request body
     * @param textPayload   {@code request.payload} coerced to a string (only meaningful for {@code "text"})
     */
    public List<VoiceflowTrace> interact(
            UUID projectId, String versionId, UUID explicitAgentId, String userId,
            String actionType, String textPayload) {
        return interact(projectId, versionId, explicitAgentId, userId, actionType, textPayload, null);
    }

    /**
     * As above, plus Voiceflow's {@code state.variables} ({@code stateVariables}, may be
     * {@code null}): validated exactly like the platform API's initial state (see
     * {@link ConversationStateService}; a 400's {@code field} is {@code state.variables[.key]}),
     * before any conversation is created. If this request creates the {@code (agent, userId)}
     * session, the variables seed it (over declared defaults); if the session already exists — a
     * later {@code text} turn, or a {@code launch} on an existing session — they're merged into its
     * state before the turn runs (set/overwrite; {@code null} removes; other keys untouched).
     */
    public List<VoiceflowTrace> interact(
            UUID projectId, String versionId, UUID explicitAgentId, String userId,
            String actionType, String textPayload, JsonNode stateVariables) {
        if (actionType == null || actionType.isBlank()) {
            throw new IllegalArgumentException("request.type is required");
        }

        EnvironmentEntity environment = resolveEnvironment(projectId, versionId);
        // Traffic-split routing happens here, before agent resolution: a split's target
        // environment can have an entirely different agent roster than the source, so every
        // downstream step (agent resolution, conversation lookup/creation, the turn itself) must
        // use whatever environment id comes back from this call, not the pre-split one. See this
        // class's javadoc "Traffic-split routing" section.
        UUID routedEnvironmentId = trafficSplitResolver.resolveEnvironment(environment.getId(), userId);
        UUID agentId = resolveAgentId(routedEnvironmentId, explicitAgentId, userId);
        if (!"launch".equals(actionType) && !"text".equals(actionType)) {
            throw new IllegalArgumentException(
                    "Unsupported request.type '" + actionType + "'. This compatibility endpoint "
                            + "supports 'launch' and 'text' only - intent/event/action/file/no-reply/end "
                            + "requests are an explicit, documented gap in this pass.");
        }
        // Reserved replay-clock keys (__clock_override/__clock_frozen) are stripped first and only
        // honoured when this request creates the conversation (see ReservedClockKeys).
        ReservedClockKeys.Extracted reserved =
                ReservedClockKeys.extract(stateVariables, "state.variables");
        Map<String, JsonNode> variables =
                conversationStateService.validateForAgent(agentId, reserved.variables(), "state.variables");
        boolean[] created = new boolean[1];
        UUID conversationId = findOrCreateConversation(agentId, userId, variables, reserved, created);
        shapeObservations.observe(routedEnvironmentId, variables, StateShapeObservationService.Source.VOICEFLOW);
        // conversation.started function messages (docs/functions.md "Conversation hooks"): returned by
        // the request that created the conversation, before anything else.
        List<VoiceflowTrace> opening = created[0] ? openingTraces(conversationId) : List.of();

        return switch (actionType) {
            case "launch" -> handleLaunch(opening);
            case "text" -> prepend(opening, handleText(conversationId, textPayload));
            default -> throw new IllegalArgumentException(
                    "Unsupported request.type '" + actionType + "'. This compatibility endpoint "
                            + "supports 'launch' and 'text' only - intent/event/action/file/no-reply/end "
                            + "requests are an explicit, documented gap in this pass.");
        };
    }

    private EnvironmentEntity resolveEnvironment(UUID projectId, String versionId) {
        if (versionId != null && !versionId.isBlank()) {
            return environmentRepository.findByProjectIdAndBranchName(projectId, versionId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "No environment with branch_name '" + versionId + "' in this key's project. "
                                    + "The versionID header is matched literally against an environment's "
                                    + "branch name here - Voiceflow's own 'production'/'development' aliases "
                                    + "have no special meaning on this platform."));
        }
        return environmentRepository.findByProjectId(projectId).stream()
                .filter(EnvironmentEntity::isDefault)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "No versionID header given and this key's project has no default environment; "
                                + "pass versionID explicitly (matched against an environment's branch_name)."));
    }

    /**
     * Resolves which agent this call's turn runs against, given {@code environmentId} (the
     * <b>routed, post-traffic-split</b> environment — see this class's javadoc "Traffic-split
     * routing" section; callers must never pass the pre-split environment id here).
     *
     * <p><b>Rewritten</b>: this used to filter {@code agentRepository.findByEnvironmentId(...)} on
     * {@code agent.getParentAgentId() == null} ("top-level, non-subagent") to auto-pick a single
     * agent — but {@code parentAgentId} is confirmed dead (never written by anything in this
     * codebase; subagent relationships live entirely in {@code agent_subagent_edges}), so that
     * filter matched <em>every</em> agent in the environment, silently misbehaving (throwing a
     * "too many agents" 400 the moment an environment had more than one agent at all, regardless of
     * hierarchy). Replaced entirely with the real Oracle main-agent concept: an explicit
     * {@code agentId} query-param extension still wins outright; otherwise this reads the resolved
     * environment's {@code mainAgentId}, auto-provisioning one lazily via
     * {@code MainAgentProvisioner#getOrCreateMainAgent} for a legacy environment that never had
     * one set (see that method's javadoc — this is one of its two lazy, non-best-effort call sites;
     * a provisioning failure here propagates rather than being swallowed, since there is no agent
     * left to route to otherwise).
     */
    private UUID resolveAgentId(UUID environmentId, UUID explicitAgentId, String userId) {
        if (explicitAgentId != null) {
            AgentEntity agent = agentRepository.findById(explicitAgentId)
                    .orElseThrow(() -> new IllegalArgumentException("No agent " + explicitAgentId));
            if (!agent.getEnvironmentId().equals(environmentId)) {
                throw new IllegalArgumentException(
                        "agentId " + explicitAgentId + " does not belong to the resolved environment");
            }
            return explicitAgentId;
        }
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new IllegalArgumentException("Environment not found: " + environmentId));
        if (environment.getMainAgentId() != null) {
            return environment.getMainAgentId();
        }
        return gitChangeProposalService.getOrCreateMainAgent(environmentId, userId);
    }

    private List<VoiceflowTrace> openingTraces(UUID conversationId) {
        FunctionHookService hooks = functionHookService.getIfAvailable();
        if (hooks == null) {
            return List.of();
        }
        return hooks.openingMessages(conversationId).stream()

                .map(m -> new VoiceflowTrace("text", Map.of("message", m.content())))
                .toList();
    }

    private static List<VoiceflowTrace> prepend(List<VoiceflowTrace> first, List<VoiceflowTrace> rest) {
        if (first.isEmpty()) {
            return rest;
        }
        List<VoiceflowTrace> all = new ArrayList<>(first);
        all.addAll(rest);
        return all;
    }

    private UUID findOrCreateConversation(UUID agentId, String userId, Map<String, JsonNode> variables,
                                          ReservedClockKeys.Extracted reserved,
                                          boolean[] created) {
        return conversationRepository.findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(agentId, userId)
                // An ended transcript (POST /api/v1/conversations/{id}/end, V4 session end) is closed:
                // the user's next interaction starts a new one, like Voiceflow.
                .filter(existing -> !"ENDED".equalsIgnoreCase(existing.getStatus()))
                .map(existing -> {
                    if (reserved.present()) {
                        // Checked before any write: the clock pin is creation-only.
                        throw ReservedClockKeys.notAtCreation(reserved.presentField());
                    }
                    if (!variables.isEmpty()) {
                        conversationStateService.merge(existing.getId(), variables, ActorType.SYSTEM, "runtime:" + userId);
                    }
                    return existing.getId();
                })
                .orElseGet(() -> {
                    created[0] = true;
                    return reserved.pin() == null
                        ? chatExecutionService.startConversation(agentId, userId, variables)
                        : chatExecutionService.startConversation(agentId, userId, variables, reserved.pin());
                });
    }

    /**
     * Voiceflow's real "launch" typically plays a configured greeting. Here the greeting comes from
     * {@code conversation.started} functions: a launch that created the conversation returns their
     * messages as {@code text} traces (slug order). A launch on an existing session, or with no such
     * function, returns no traces. The conversation itself is still created above, so a following
     * {@code text} call has somewhere to attach.
     */
    private List<VoiceflowTrace> handleLaunch(List<VoiceflowTrace> opening) {
        return opening;
    }

    private List<VoiceflowTrace> handleText(UUID conversationId, String message) {
        List<ChatEvent> events = chatExecutionService.streamTurn(conversationId, message == null ? "" : message)
                .collectList()
                .block();

        List<VoiceflowTrace> traces = new ArrayList<>();
        String fullResponse = null;
        if (events != null) {
            for (ChatEvent event : events) {
                if (event instanceof ChatEvent.ToolCallStartEvent start) {
                    traces.add(new VoiceflowTrace("debug", Map.of(
                            "message", "Called tool: " + start.toolName(),
                            "level", "info")));
                } else if (event instanceof ChatEvent.DelegationStartEvent delegation) {
                    traces.add(new VoiceflowTrace("debug", Map.of(
                            "message", "Delegated to subagent: " + delegation.childAgentSlug(),
                            "level", "info")));
                } else if (event instanceof ChatEvent.DoneEvent done) {
                    fullResponse = done.fullResponse();
                } else if (event instanceof ChatEvent.ErrorEvent error) {
                    throw new IllegalStateException("Agent turn failed: " + error.message());
                }
            }
        }
        if (fullResponse != null) {
            traces.add(new VoiceflowTrace("text", Map.of("message", fullResponse)));
        }
        traces.add(new VoiceflowTrace("end", Map.of()));
        return traces;
    }
}
