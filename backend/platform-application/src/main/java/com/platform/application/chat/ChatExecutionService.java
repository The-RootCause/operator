package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.clock.ClockPin;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.domain.ModelConfig;
import com.platform.langchain4j.assembly.AssemblyRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.UUID;

/**
 * The chat runtime's entry point: starts conversations and streams turns as a {@link Flux} of
 * {@link ChatEvent}s that {@code platform-api}'s SSE controller (and the V3/V4 runtimes) relay.
 * A thin facade over its collaborators:
 * <ul>
 *   <li>{@link ConversationStarter} — conversation creation, initial state seeding,
 *       {@code conversation.started} webhook and function hook (opening messages);
 *   <li>{@link HopLoopRunner} — one turn as a loop of agent hops (routing via
 *       {@code chat/routing/AgentRouter}, hop cap and its fallback reply, transfer/return);
 *   <li>{@link TurnStreamObserver} — forwards one hop's token stream and tool events into the SSE
 *       {@link Flux};
 *   <li>{@link TurnContextAssembler} — builds each hop's {@link AssemblyRequest} (model, tools, KB
 *       retrievers, memory), and the model-connection draft request;
 *   <li>{@link TurnPersistence} — messages, trace rows, turn state, {@code end_conversation}.
 * </ul>
 */
@Service
public class ChatExecutionService {

    /** Neutral reply when the hop cap ends a turn in which no hop produced text (docs/agent-routing.md). */
    public static final String DEFAULT_HOP_CAP_FALLBACK_MESSAGE = HopLoopRunner.DEFAULT_HOP_CAP_FALLBACK_MESSAGE;

    /** Reserved state key: truthy after a turn = end the conversation (docs/functions.md). */
    public static final String END_CONVERSATION_STATE_KEY = TurnPersistence.END_CONVERSATION_STATE_KEY;

    /**
     * Synthetic, neutral user turn put in front of a chat memory that would otherwise start with an
     * assistant message (a {@code conversation.started} opening message): providers that require the
     * first non-system message to be a user message keep working. Never persisted, so never shown in
     * transcripts.
     */
    public static final String CONVERSATION_OPENED_MARKER = TurnContextAssembler.CONVERSATION_OPENED_MARKER;

    private final ConversationStarter conversationStarter;
    private final HopLoopRunner hopLoopRunner;
    private final TurnContextAssembler turnContextAssembler;

    public ChatExecutionService(ConversationStarter conversationStarter, HopLoopRunner hopLoopRunner,
                                TurnContextAssembler turnContextAssembler) {
        this.conversationStarter = conversationStarter;
        this.hopLoopRunner = hopLoopRunner;
        this.turnContextAssembler = turnContextAssembler;
    }

    /**
     * Starts a new conversation with {@code agentId} on behalf of {@code principalId}.
     *
     * <p><b>Deliberately not traffic-split-aware.</b> {@code com.platform.application.traffic
     * .TrafficSplitResolver} is wired into the Voiceflow-compatible interact endpoint
     * ({@code VoiceflowCompatService.interact}), where {@code userId} is an anonymous external
     * end-user the platform is dynamically routing between environment variants. This entrypoint is
     * different: it backs {@code ConversationController}'s
     * {@code /api/v1/environments/{envId}/agents/{agentId}/conversations}, called from this
     * platform's own internal "Chat" testing UI, where an authenticated org user has already
     * explicitly picked a specific environment and agent from a dropdown, and {@code principalId}
     * is that authenticated user's own id (see {@code AuthenticatedPrincipals.principalId}) — not an
     * external customer being split-tested. Silently overriding an explicit environment choice with
     * a traffic-split target here would be surprising and wrong for a UI whose entire point is
     * letting someone test one exact environment/agent combination. If a genuine external-end-user
     * concept is ever added to this path, revisit this decision.
     */
    public UUID startConversation(UUID agentId, String principalId) {
        return startConversation(agentId, principalId, Map.of());
    }

    /**
     * {@link #startConversation(UUID, String)} with a caller-supplied initial state, already
     * validated by {@link ConversationStateService#validate} (this method trusts it). Merge order:
     * declared defaults, then {@code initialState} on top — a {@code null} value in
     * {@code initialState} suppresses that key's default. Seeding happens before this method
     * returns, so the very first {@link #streamTurn} already sees every key in {@code {{state.x}}}
     * instructions/tool templates, JS tools' {@code state} and STATE param bindings (all of which
     * read live {@code conversation_state} rows at turn start).
     */
    public UUID startConversation(UUID agentId, String principalId, Map<String, JsonNode> initialState) {
        return startConversation(agentId, principalId, initialState, null);
    }

    /**
     * {@link #startConversation(UUID, String, Map)} with an optional replay clock pin
     * ({@link ClockPin}; {@code null} = wall clock). The pin is stored on the row at creation — the
     * only time it can be set — so everything that runs during creation already reads the pinned
     * {@link com.platform.application.clock.ConversationClock}. See {@link ConversationStarter}.
     */
    public UUID startConversation(UUID agentId, String principalId, Map<String, JsonNode> initialState,
                                  ClockPin clockPin) {
        return conversationStarter.startConversation(agentId, principalId, initialState, clockPin);
    }

    /**
     * Environment-level, Oracle-routed conversation start: resolves — auto-provisioning if
     * necessary, see {@code MainAgentProvisioner#getOrCreateMainAgent}'s javadoc for the full
     * resolution order — {@code environmentId}'s designated main agent, then starts a conversation
     * against it via the existing {@link #startConversation} (unchanged signature/behavior). This is
     * the lazy-provisioning safety net for the common "no git provider configured yet" case: unlike
     * the eager provisioning attempted at project/environment creation time (best-effort, swallowed
     * on failure there), a failure here propagates — there is no agent left to route this
     * conversation to if Oracle truly cannot be provisioned.
     *
     * <p>Backs the new, additive {@code POST /api/v1/environments/{envId}/conversations} endpoint.
     * The existing explicit-agent {@code POST .../agents/{agentId}/conversations} endpoint (this
     * platform's internal Chat testing UI, see {@link #startConversation}'s own javadoc) is
     * untouched — both endpoints coexist.
     */
    public UUID startConversationForEnvironment(UUID environmentId, String principalId) {
        return startConversationForEnvironment(environmentId, principalId, Map.of());
    }

    /** {@link #startConversationForEnvironment(UUID, String)} with a validated initial state — see
     * {@link #startConversation(UUID, String, Map)}. */
    public UUID startConversationForEnvironment(UUID environmentId, String principalId, Map<String, JsonNode> initialState) {
        return startConversationForEnvironment(environmentId, principalId, initialState, null);
    }

    /** {@link #startConversationForEnvironment(UUID, String, Map)} with an optional replay clock pin. */
    public UUID startConversationForEnvironment(UUID environmentId, String principalId, Map<String, JsonNode> initialState,
                                                ClockPin clockPin) {
        return conversationStarter.startConversationForEnvironment(environmentId, principalId, initialState, clockPin);
    }

    /**
     * Streams one turn of {@code conversationId}: persists the user's message, assembles the
     * agent, and bridges the resulting {@code TokenStream} into a hot {@link Flux} of
     * {@link ChatEvent}s. The flux completes (or errors) when the turn finishes.
     */
    public Flux<ChatEvent> streamTurn(UUID conversationId, String userMessage) {
        return streamTurn(conversationId, userMessage, TurnExtras.NONE);
    }

    /**
     * {@link #streamTurn(UUID, String)} with {@link TurnExtras} (V4 {@code file} action): the model
     * gets {@code extras.modelText()} (when set) plus {@code extras.contents()} (images), while the
     * transcript keeps {@code userMessage} with {@code extras.messageMetadata()} on the message row.
     * Runs in {@link HopLoopRunner}.
     */
    public Flux<ChatEvent> streamTurn(UUID conversationId, String userMessage, TurnExtras extras) {
        return hopLoopRunner.streamTurn(conversationId, userMessage, extras);
    }

    /**
     * Draft-test entry point for language-model connections (contract v2 §1): the
     * {@link AssemblyRequest} {@code agentId} would get for a real turn (its instructions, granted
     * tools, KB retrievers, delegatable subagents), but wired to {@code draftModel} (an unsaved
     * {@link ModelConfig}) and {@code decryptedApiKey}. Nothing is persisted: there's no conversation
     * row ({@code conversationId = null}, so {@code state} resolves empty), no history, no trace or
     * audit rows. Tools granted to the agent are real and DO execute when the model calls them,
     * exactly like the chat console and {@code POST /api/v1/tools/test-run}.
     */
    public AssemblyRequest buildDraftAssemblyRequest(UUID agentId, String prompt, ModelConfig draftModel, String decryptedApiKey) {
        return turnContextAssembler.buildDraftAssemblyRequest(agentId, prompt, draftModel, decryptedApiKey);
    }
}
