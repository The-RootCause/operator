package com.platform.application.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.List;

/**
 * OIDC discovery, run once when an org admin saves the SSO config (never per login).
 *
 * <p>Normal case: Spring's own {@link ClientRegistrations#fromIssuerLocation} (fetches
 * {@code <issuer>/.well-known/openid-configuration} and validates the issuer).
 *
 * <p><b>Public/internal split</b> ({@code backchannelBaseUrl}): when the IdP's public issuer isn't
 * reachable from the backend (local Docker: Gitea is {@code http://localhost:23001/} to the browser
 * and inside every token's {@code iss}, but {@code http://gitea:3000} from the backend container),
 * the discovery document is fetched from the back-channel base instead, its {@code issuer} must
 * still equal the configured public issuer, and the server-to-server endpoints (token, userinfo,
 * JWKS) are re-pointed onto the back-channel origin. The authorization endpoint (browser) and the
 * expected {@code iss} stay public.
 */
@Component
public class OidcDiscoveryClient {

    private final ObjectMapper objectMapper;
    private final RestClient restClient = RestClient.create();

    public OidcDiscoveryClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public OidcProviderMetadata discover(String issuer, String backchannelBaseUrl, List<String> scopes) {
        if (backchannelBaseUrl == null || backchannelBaseUrl.isBlank()) {
            ClientRegistration reg = ClientRegistrations.fromIssuerLocation(issuer)
                    .registrationId("discovery").clientId("discovery").build();
            ClientRegistration.ProviderDetails p = reg.getProviderDetails();
            return new OidcProviderMetadata(p.getIssuerUri(), p.getAuthorizationUri(), p.getTokenUri(),
                    p.getUserInfoEndpoint().getUri(), p.getJwkSetUri(), scopes, null);
        }
        String base = stripTrailingSlash(backchannelBaseUrl);
        // Issuer path kept (e.g. Keycloak's /realms/x), origin swapped for the back-channel one.
        String discoveryUrl = stripTrailingSlash(rebase(issuer, base)) + "/.well-known/openid-configuration";
        String body = restClient.get().uri(discoveryUrl).retrieve().body(String.class);
        JsonNode doc;
        try {
            doc = objectMapper.readTree(body);
        } catch (Exception e) {
            throw new IllegalArgumentException("Discovery document at " + discoveryUrl + " is not valid JSON");
        }
        String docIssuer = doc.path("issuer").asText(null);
        if (docIssuer == null || !stripTrailingSlash(docIssuer).equals(stripTrailingSlash(issuer))) {
            throw new IllegalArgumentException("Discovery issuer '" + docIssuer + "' does not match configured issuer '"
                    + issuer + "'");
        }
        return new OidcProviderMetadata(
                docIssuer,
                doc.path("authorization_endpoint").asText(null),
                rebase(doc.path("token_endpoint").asText(null), base),
                rebase(doc.path("userinfo_endpoint").asText(null), base),
                rebase(doc.path("jwks_uri").asText(null), base),
                scopes,
                base);
    }

    /** Moves {@code url}'s path/query onto {@code base}'s scheme+authority. */
    static String rebase(String url, String base) {
        if (url == null || url.isBlank()) {
            return null;
        }
        URI u = URI.create(url);
        String pathAndQuery = (u.getRawPath() == null ? "" : u.getRawPath()) + (u.getRawQuery() != null ? "?" + u.getRawQuery() : "");
        URI b = URI.create(base);
        return b.getScheme() + "://" + b.getRawAuthority() + pathAndQuery;
    }

    static String stripTrailingSlash(String s) {
        return s != null && s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
