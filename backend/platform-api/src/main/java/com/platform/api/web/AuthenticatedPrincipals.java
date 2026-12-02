package com.platform.api.web;

import com.platform.application.identity.PlatformPrincipal;
import org.springframework.security.core.Authentication;

import java.util.Optional;
import java.util.UUID;

/**
 * Stable identity attributes of the authenticated caller. Every interactive login path (password
 * form login, OIDC SSO) produces a {@link PlatformPrincipal}, so {@link #principalId} is always the
 * platform's own {@code users.id} — what audit {@code actor_id} and every {@code principalId}
 * parameter receive. Non-user callers (e.g. runtime API keys) fall back to
 * {@link Authentication#getName()}.
 */
public final class AuthenticatedPrincipals {

    private static final String ANONYMOUS = "anonymous";

    private AuthenticatedPrincipals() {
    }

    public static String principalId(Authentication authentication) {
        if (authentication == null) {
            return ANONYMOUS;
        }
        if (authentication.getPrincipal() instanceof PlatformPrincipal p) {
            return p.userId().toString();
        }
        return authentication.getName();
    }

    public static Optional<UUID> userId(Authentication authentication) {
        return platformPrincipal(authentication).map(PlatformPrincipal::userId);
    }

    public static Optional<PlatformPrincipal> platformPrincipal(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return Optional.empty();
        }
        return authentication.getPrincipal() instanceof PlatformPrincipal p ? Optional.of(p) : Optional.empty();
    }

    /** The user's email, or {@code null} if absent/unauthenticated. */
    public static String email(Authentication authentication) {
        return platformPrincipal(authentication).map(PlatformPrincipal::email).orElse(null);
    }
}
