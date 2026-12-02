package com.platform.application.apikey;

import java.util.UUID;

/**
 * The resolved identity of a validated runtime API key, set as the {@code Authentication}
 * principal by {@code platform-api}'s {@code RuntimeApiKeyAuthenticationFilter} for requests on
 * the {@code /state/user/**} and {@code /state/transcript/**} chain. Controllers use {@code projectId} to verify a request's own
 * {@code projectID} path/query param actually matches the key's issuing project - a key must only
 * ever work for the project it was issued for.
 */
public record RuntimeApiKeyPrincipal(UUID projectId, UUID keyId, String keyPrefix) {

    /** Actor label for audit rows / {@code STATE_UPDATE} timeline payloads written with this key. */
    public String actor() {
        return "runtime:" + keyPrefix;
    }
}
