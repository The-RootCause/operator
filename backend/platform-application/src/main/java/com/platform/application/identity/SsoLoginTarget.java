package com.platform.application.identity;

import java.util.UUID;

/**
 * Where {@code GET /auth/sso/{orgSlug}} sends the browser: Spring Security's own login-initiation
 * endpoint for the org's registration ({@code /oauth2/authorization/<registrationId>}).
 *
 * @param kind {@code OIDC} (SAML not implemented yet — see OrgSsoConfigService)
 */
public record SsoLoginTarget(UUID orgId, String orgSlug, String registrationId, String kind) {

    public String loginPath() {
        return "/oauth2/authorization/" + registrationId;
    }
}
