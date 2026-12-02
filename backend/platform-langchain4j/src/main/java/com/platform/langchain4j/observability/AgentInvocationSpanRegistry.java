package com.platform.langchain4j.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.springframework.stereotype.Component;

import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Shared, in-memory {@code invocationId -> span} map used to correlate the several
 * {@code dev.langchain4j.observability.api.listener.AiServiceListener} callbacks that fire for one
 * agent invocation (started/completed/error/tool-executed) into a single OpenTelemetry span tree —
 * the same pattern OpenInference's own (unpublished) reference instrumentation uses internally
 * (see {@code LangChain4jInstrumentor}'s {@code aiServiceSpans}/{@code llmSpans} maps).
 *
 * <p>A single Spring bean instance is shared by {@link AgentInvocationStartedListener} (which
 * creates the span, opens the {@link Scope} that makes it the ambient current span for the rest of
 * the invocation, and puts both here), {@link ToolSpanDecorator} (which reads the
 * stored {@link Context} to explicitly parent a child TOOL span — it doesn't rely on ambient
 * context at all), and {@link AgentInvocationCompletedListener}/{@link AgentInvocationErrorListener}
 * (which remove the entry, close the {@link Scope}, and end the span).
 *
 * <p><b>Why the {@link Scope} matters</b>: {@link TracingChatModelListener} parents each LLM-call
 * span via plain ambient {@code Context.current()} (it has no invocation id to look up in this
 * registry). That only resolves to this AGENT span if something actually called
 * {@code span.makeCurrent()} and kept the resulting {@link Scope} open for the LLM call's duration.
 * Storing only a {@link Context} (computed once, never activated) without a {@link Scope} makes
 * every {@code chat_model.generate} span land as its own disconnected root trace instead of
 * nesting under {@code agent.invoke}, whichever OTel backend receives the spans.
 *
 * <p><b>Cross-invocation correlation (the delegation-boundary fix)</b>: ambient {@code Scope}
 * propagation (the mechanism above) only survives as long as everything stays on one thread.
 * Confirmed live (thread-name + span-validity logging) that it does NOT survive a delegated
 * subagent's own invocation: LangChain4j's streaming pipeline hops from the original calling thread
 * onto a Reactor {@code boundedElastic} scheduler thread before a tool call (including
 * {@code DelegatingSubagentTool}'s {@code delegate_to_*} call) is actually dispatched — by the time
 * the child's own {@link AgentInvocationStartedListener#onEvent} fires, {@code Context.current()}
 * is already empty, even with {@code executeToolsConcurrently(Context.taskWrapping(...))} wired
 * (that only restores whatever was captured AT SUBMISSION time, which was already empty on the
 * boundedElastic thread). Rather than chase that hop inside LangChain4j's own internals, this
 * registry adds a second, ambient-context-independent correlation path keyed by
 * {@code conversationId} (which a delegated child shares with its parent — see this module's
 * {@code CLAUDE.md} "Conventions" section) instead of {@code invocationId} (which a child never
 * shares with its parent): {@link AgentAssemblerImpl}'s assembled {@code Assistant} wrapper stashes
 * the about-to-start invocation's {@code conversationId} into {@link #setStartingConversationId} in
 * a plain {@link ThreadLocal}, immediately before calling the real, unwrapped {@code Assistant}'s
 * {@code chat(...)} — {@code AiServiceStartedEvent} fires synchronously inside that same call, on
 * the same thread (confirmed via decompiling {@code DefaultAiServices}'s dynamic-proxy
 * {@code invoke()} — the event is built and fired before {@code chat()} returns the
 * {@code TokenStream}), so this one hand-off never needs to cross the broken thread hop.
 * {@link AgentInvocationStartedListener#onEvent} consumes it immediately and looks up
 * {@link #parentContextForConversation} — the top of a per-conversation stack pushed by
 * {@link #put} and popped by {@link #remove} — to find its real parent explicitly, falling back to
 * ambient {@code Context.current()} only when there is none (the normal, non-delegated case).
 * Known limitation, accepted rather than engineered around: two SIBLING delegations dispatched
 * genuinely concurrently (LangChain4j's {@code executeToolsConcurrently} requesting more than one
 * tool call at once) racing to push onto the same conversation's stack can attribute a
 * grandchild's parent ambiguously between the two siblings — inherent to "which sibling is
 * currently on top" being genuinely undefined under real concurrency, not a bug in the stack
 * itself, and no worse than today's alternative of no correlation at all.
 */
@Component
public class AgentInvocationSpanRegistry {

    private final Map<String, ActiveSpan> activeSpans = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<ActiveSpan>> activeSpansByConversation = new ConcurrentHashMap<>();
    private final ThreadLocal<StartingInvocation> startingInvocation = new ThreadLocal<>();
    // conversationId -> end-user id for OpenInference user.id on the turn's root span. Bounded by a
    // crude clear-at-cap: it's a best-effort label, never a correctness requirement.
    private final Map<UUID, String> userByConversation = new ConcurrentHashMap<>();
    private static final int MAX_TRACKED_USERS = 10_000;

    /**
     * What the assembled {@code Assistant} wrapper knows about the invocation it is about to start:
     * the conversation (parent lookup + {@code session.id}), the environment (project routing +
     * secret redaction) and the agent (span name / {@code agent.name}).
     */
    public record StartingInvocation(UUID conversationId, UUID environmentId, UUID agentId, String agentName) {
    }

    void put(String invocationId, Span span, Context context, Scope scope, UUID conversationId) {
        ActiveSpan activeSpan = new ActiveSpan(span, context, scope, conversationId);
        activeSpans.put(invocationId, activeSpan);
        if (conversationId != null) {
            activeSpansByConversation.computeIfAbsent(conversationId, id -> new ConcurrentLinkedDeque<>())
                    .addLast(activeSpan);
        }
    }

    ActiveSpan get(String invocationId) {
        return activeSpans.get(invocationId);
    }

    ActiveSpan remove(String invocationId) {
        ActiveSpan removed = activeSpans.remove(invocationId);
        if (removed != null && removed.conversationId() != null) {
            activeSpansByConversation.computeIfPresent(removed.conversationId(), (id, deque) -> {
                deque.remove(removed);
                return deque.isEmpty() ? null : deque;
            });
        }
        return removed;
    }

    /**
     * The most recently started, not-yet-completed invocation's {@link Context} for this
     * conversation — i.e. a delegated child's real parent, looked up explicitly instead of relying
     * on ambient propagation. {@code null} when this is a top-level turn (nothing pushed yet) or no
     * {@code conversationId} was available.
     */
    public Context parentContextForConversation(UUID conversationId) {
        if (conversationId == null) {
            return null;
        }
        Deque<ActiveSpan> deque = activeSpansByConversation.get(conversationId);
        ActiveSpan top = deque == null ? null : deque.peekLast();
        return top == null ? null : top.context();
    }

    /**
     * The currently-open invocation span for this conversation, if any — the same top-of-stack
     * {@link #parentContextForConversation} already exposes, but returning the {@link Span} itself
     * rather than a derived {@link Context} so a caller outside this package (namely
     * {@code platform-application}'s {@code ToolVariablesPortImpl}, which both modules'
     * dependency direction allows — {@code platform-application} depends on this module, not the
     * other way around) can attach a {@code span.addEvent(...)} for a state change onto whichever
     * agent/tool invocation is actually running when it happens. {@link Optional#empty()} when
     * nothing is currently open for this conversation (e.g. a state write happening outside any
     * turn, which shouldn't occur in practice but is handled gracefully rather than assumed away).
     */
    public Optional<Span> activeSpanForConversation(UUID conversationId) {
        if (conversationId == null) {
            return Optional.empty();
        }
        Deque<ActiveSpan> deque = activeSpansByConversation.get(conversationId);
        ActiveSpan top = deque == null ? null : deque.peekLast();
        return Optional.ofNullable(top).map(ActiveSpan::span);
    }

    /**
     * Called by {@link AgentAssemblerImpl}'s assembled {@code Assistant} wrapper, on the same
     * thread and immediately before it calls the real {@code Assistant.chat(...)} — see this
     * class's javadoc for why that timing is what makes this safe despite being
     * {@link ThreadLocal}-based.
     */
    public void setStartingConversationId(UUID conversationId) {
        startingInvocation.set(new StartingInvocation(conversationId, null, null, null));
    }

    /** Records who a conversation's turns are for ({@code user.id}); {@code null} clears it. */
    public void setConversationUser(UUID conversationId, String userId) {
        if (conversationId == null) {
            return;
        }
        if (userId == null || userId.isBlank()) {
            userByConversation.remove(conversationId);
            return;
        }
        if (userByConversation.size() >= MAX_TRACKED_USERS) {
            userByConversation.clear();
        }
        userByConversation.put(conversationId, userId);
    }

    String userForConversation(UUID conversationId) {
        return conversationId == null ? null : userByConversation.get(conversationId);
    }

    /** Same hand-off as {@link #setStartingConversationId}, with environment and agent identity. */
    public void setStartingInvocation(StartingInvocation invocation) {
        startingInvocation.set(invocation);
    }

    /** Always call after the {@code chat(...)} call this conversationId was set for returns. */
    public void clearStartingConversationId() {
        startingInvocation.remove();
    }

    /** Get-and-clear: {@link AgentInvocationStartedListener} is this value's only consumer. */
    UUID consumeStartingConversationId() {
        StartingInvocation value = consumeStartingInvocation();
        return value == null ? null : value.conversationId();
    }

    /** Get-and-clear variant returning everything the wrapper handed over. */
    StartingInvocation consumeStartingInvocation() {
        StartingInvocation value = startingInvocation.get();
        startingInvocation.remove();
        return value;
    }

    record ActiveSpan(Span span, Context context, Scope scope, UUID conversationId) {
    }
}
