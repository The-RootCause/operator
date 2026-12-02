package com.platform.application.audit;

import com.platform.application.identity.PlatformPrincipal;
import org.springframework.security.core.Authentication;

/**
 * Extracts the acting human's email from the current {@link Authentication}: every interactive
 * login path (password, OIDC SSO) produces a {@link PlatformPrincipal}. Returns {@code null} —
 * never a placeholder — when there's no authenticated platform user (background work, runtime API
 * key callers).
 */
final class AuthenticatedEmailResolver {

    private AuthenticatedEmailResolver() {
    }

    static String resolveEmail(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication.getPrincipal() instanceof PlatformPrincipal p ? p.email() : null;
    }
}
