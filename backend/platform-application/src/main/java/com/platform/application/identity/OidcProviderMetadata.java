package com.platform.application.identity;

import java.util.List;

/** Non-secret OIDC provider metadata stored in {@code org_sso_providers.config}. */
public record OidcProviderMetadata(
        String issuer,
        String authorizationUri,
        String tokenUri,
        String userInfoUri,
        String jwkSetUri,
        List<String> scopes,
        String backchannelBaseUrl) {
}
