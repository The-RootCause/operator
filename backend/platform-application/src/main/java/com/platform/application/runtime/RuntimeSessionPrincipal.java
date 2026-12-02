package com.platform.application.runtime;

import java.util.UUID;

/**
 * The authenticated identity on {@code /v4/interact/**}: a live V4 session resolved from its
 * {@code sessionKey} by {@code platform-api}'s {@code RuntimeSessionAuthenticationFilter}.
 */
public record RuntimeSessionPrincipal(
        UUID sessionId, UUID projectId, UUID environmentId, UUID conversationId, String userId, String keyPrefix) {

    /** Actor label for audit rows / {@code STATE_UPDATE} timeline payloads written by this session. */
    public String actor() {
        return "runtime:" + keyPrefix;
    }
}
