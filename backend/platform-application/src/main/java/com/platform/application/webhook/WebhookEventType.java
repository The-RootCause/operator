package com.platform.application.webhook;

import java.util.Arrays;

/**
 * The set of conversation-lifecycle events an outbound {@code webhook_subscriptions} row can
 * subscribe to. {@link #wireValue()} is the dotted string used both in {@code event_types} rows
 * and in the delivered payload envelope's {@code event} field / {@code X-Webhook-Event} header
 * (e.g. {@code conversation.started}) — never this enum constant's Java name.
 *
 * <p>{@link #CONVERSATION_ENDED} is delivered when a conversation ends: a V4 session end
 * ({@code RuntimeSessionService}) or {@code POST /api/v1/conversations/{id}/end}
 * ({@code ConversationLifecycleService}).
 */
public enum WebhookEventType {
    CONVERSATION_STARTED("conversation.started"),
    CONVERSATION_ENDED("conversation.ended"),
    MESSAGE_RECEIVED("message.received"),
    MESSAGE_SENT("message.sent"),
    TOOL_CALLED("tool.called"),
    /** V4 runtime session created ({@code POST /v4/sessions/...}). Voiceflow-shaped body, see {@link WebhookDeliveryService#deliverRuntimeEvent}. */
    RUNTIME_SESSION_START("runtime.session.start"),
    /** V4 runtime session ended (end action, replaced, inactivity timeout). Voiceflow-shaped body. */
    RUNTIME_SESSION_END("runtime.session.end"),
    /** A human handoff was requested and accepted by the handoff service ({@code POST /conversations} 2xx). */
    CONVERSATION_HANDOFF_REQUESTED("conversation.handoff.requested"),
    /** A human agent joined (inbound {@code agent.joined}, or the first agent message). */
    CONVERSATION_HANDOFF_STARTED("conversation.handoff.started"),
    /** The handoff ended (inbound {@code conversation.ended}, or the user returned to the AI); the AI resumes. */
    CONVERSATION_HANDOFF_ENDED("conversation.handoff.ended"),
    /** A function run finished (SUCCEEDED, FAILED or SKIPPED) — docs/functions.md. */
    FUNCTION_RUN_COMPLETED("function.run.completed");

    private final String wireValue;

    WebhookEventType(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    /** @throws IllegalArgumentException if {@code value} doesn't match any known wire value —
     * surfaces as a 400 via {@code GlobalExceptionHandler} when called from a controller path. */
    public static WebhookEventType fromWireValue(String value) {
        return Arrays.stream(values())
                .filter(type -> type.wireValue.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown webhook event type: " + value));
    }
}
