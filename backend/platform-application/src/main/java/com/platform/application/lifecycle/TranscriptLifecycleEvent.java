package com.platform.application.lifecycle;

import java.util.UUID;

/**
 * One in-process event for every transcript lifecycle transition functions can trigger on
 * (docs/functions.md "Lifecycle sources"). Published as a Spring application event by:
 * <ul>
 *   <li>{@code RuntimeSessionService} (via {@link TranscriptLifecycleBridge}): V4 session end with
 *       reason {@code end}/{@code replaced} → {@link #TRANSCRIPT_ENDED}, {@code timeout} →
 *       {@link #TRANSCRIPT_TIMEOUT};</li>
 *   <li>{@code ConversationLifecycleService.end} ({@code POST /api/v1/conversations/{id}/end}) →
 *       {@link #TRANSCRIPT_ENDED};</li>
 *   <li>{@code HandoffTransitions.markEnded} → {@link #HANDOFF_ENDED}.</li>
 * </ul>
 * Listeners must never throw back into the publisher.
 *
 * @param type   one of {@link #TRANSCRIPT_ENDED}, {@link #TRANSCRIPT_TIMEOUT}, {@link #HANDOFF_ENDED}
 * @param reason free-form detail (V4 end reason, handoff end reason, caller-supplied reason), nullable
 */
public record TranscriptLifecycleEvent(UUID conversationId, UUID environmentId, String type, String reason) {

    public static final String TRANSCRIPT_ENDED = "transcript.ended";
    public static final String TRANSCRIPT_TIMEOUT = "transcript.timeout";
    public static final String HANDOFF_ENDED = "handoff.ended";
}
