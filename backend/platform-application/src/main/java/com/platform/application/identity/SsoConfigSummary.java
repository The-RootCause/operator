package com.platform.application.identity;

import java.time.Instant;
import java.util.List;

/**
 * {@code GET/PUT /api/v1/orgs/{orgId}/sso-config} response. Never contains the client secret.
 * {@code serviceProvider} is always populated (even before anything is configured) with the values
 * the customer pastes into their IdP, built from {@code platform.public-base-url}.
 *
 * @param alias   = {@code registrationId} (legacy contract field)
 * @param ssoMode {@code "oidc"} / {@code "saml"} / null (legacy contract field)
 */
public record SsoConfigSummary(
        boolean configured,
        String alias,
        String ssoMode,
        String kind,
        String registrationId,
        boolean enabled,
        String issuer,
        String clientId,
        boolean clientSecretSet,
        List<String> domains,
        Endpoints endpoints,
        String backchannelBaseUrl,
        String loginUrl,
        ServiceProvider serviceProvider,
        Instant updatedAt) {

    /** Resolved OIDC endpoints (discovered at save time, or explicit overrides). */
    public record Endpoints(String authorizationUri, String tokenUri, String userInfoUri, String jwkSetUri) {
    }

    public record ServiceProvider(Oidc oidc, Saml saml) {
    }

    /** Paste {@code redirectUri} into the IdP's OAuth app as the callback/redirect URL. */
    public record Oidc(String registrationId, String redirectUri, List<String> scopes) {
    }

    /** SAML SP values. {@code supported=false}: SAML login isn't implemented yet (save is rejected). */
    public record Saml(String registrationId, String entityId, String acsUrl, String metadataUrl, boolean supported) {
    }
}
