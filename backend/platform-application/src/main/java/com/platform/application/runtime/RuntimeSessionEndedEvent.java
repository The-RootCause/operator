package com.platform.application.runtime;

import java.util.UUID;

/**
 * Published (Spring application event, synchronously on the ending thread) after a V4 session was
 * ended by this instance, from every end path: the {@code end} action, {@code replaced} by a newer
 * session for the same user + environment, and {@code timeout} ({@link RuntimeSessionSweeper}).
 * The V4 Socket.IO server turns it into {@code session.ended {reason}} for the sockets bound to it.
 * In-process only: with several backend instances, only sockets on the instance that ended the
 * session are notified (a later {@code action.send} elsewhere still gets {@code session_not_found}).
 */
public record RuntimeSessionEndedEvent(UUID sessionId, UUID conversationId, String reason) {
}
