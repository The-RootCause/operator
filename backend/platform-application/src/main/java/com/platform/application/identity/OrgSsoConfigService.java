package com.platform.application.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.config.PlatformProperties;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.OrgSsoProviderEntity;
import com.platform.persistence.jpa.entity.OrganizationEntity;
import com.platform.persistence.jpa.repository.OrgSsoProviderRepository;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Per-org SSO provider configuration ({@code org_sso_providers}) — the platform's own OIDC client
 * registrations, consumed by Spring Security's {@code oauth2Login} via
 * {@link DbClientRegistrationRepository}. Any standard OIDC IdP works (Okta, Entra ID, Google,
 * Keycloak, authentik, Gitea, ...).
 *
 * <p><b>Request</b> (legacy {@code {providerId, config}} shape):
 * {@code providerId} {@code "oidc"|"saml"} (or {@code kind} {@code OIDC|SAML}); optional
 * {@code domains}, {@code enabled}. OIDC {@code config} keys: {@code issuer}, {@code clientId},
 * {@code clientSecret} (required on first save; omit/blank to keep the stored one),
 * {@code scopes} (default openid,profile,email), {@code backchannelBaseUrl} (see
 * {@link OidcDiscoveryClient}), and explicit overrides {@code authorizationUrl}, {@code tokenUrl},
 * {@code userInfoUrl}, {@code jwksUrl} (any of them win over discovery; with all of
 * authorization/token/jwks given, discovery is skipped).
 *
 * <p><b>SAML: not implemented yet</b> — a SAML save is rejected with 400. TODO: add
 * {@code spring-security-saml2-service-provider} (needs OpenSAML from the Shibboleth Maven repo) with
 * a DB-backed {@code RelyingPartyRegistrationRepository}, {@code saml2Login}/{@code saml2Metadata}, and
 * route the same JIT provisioning ({@link SsoProvisioningService}) through it.
 */
@Service
public class OrgSsoConfigService {

    static final List<String> DEFAULT_SCOPES = List.of("openid", "profile", "email");

    private final OrgSsoProviderRepository providerRepository;
    private final OrganizationRepository organizationRepository;
    private final DbClientRegistrationRepository clientRegistrations;
    private final OidcDiscoveryClient discoveryClient;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final String publicBaseUrl;

    public OrgSsoConfigService(
            OrgSsoProviderRepository providerRepository, OrganizationRepository organizationRepository,
            DbClientRegistrationRepository clientRegistrations, OidcDiscoveryClient discoveryClient,
            AesGcmCipher cipher, AuditService auditService, ObjectMapper objectMapper,
            PlatformProperties platformProperties) {
        this.providerRepository = providerRepository;
        this.organizationRepository = organizationRepository;
        this.clientRegistrations = clientRegistrations;
        this.discoveryClient = discoveryClient;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.publicBaseUrl = OidcDiscoveryClient.stripTrailingSlash(platformProperties.publicBaseUrl());
    }

    public static String registrationId(String orgSlug, String kind) {
        return "org-" + orgSlug + "-" + kind.toLowerCase(Locale.ROOT);
    }

    @Transactional
    public SsoConfigSummary configure(UUID orgId, String kindOrProviderId, Map<String, Object> config,
                                      List<String> domains, Boolean enabled, String actorPrincipal) {
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new NoSuchElementException("No organization " + orgId));
        String kind = kindOrProviderId == null ? null : kindOrProviderId.trim().toUpperCase(Locale.ROOT);
        if (!"OIDC".equals(kind) && !"SAML".equals(kind)) {
            throw new IllegalArgumentException("providerId must be \"oidc\" or \"saml\"");
        }
        if ("SAML".equals(kind)) {
            throw new IllegalArgumentException("SAML SSO is not supported yet - configure an OIDC provider instead");
        }
        Map<String, Object> cfg = config == null ? Map.of() : config;
        String issuer = str(cfg, "issuer");
        String clientId = str(cfg, "clientId");
        String clientSecret = str(cfg, "clientSecret");
        if (issuer == null || clientId == null) {
            throw new IllegalArgumentException("config.issuer and config.clientId are required");
        }
        Optional<OrgSsoProviderEntity> existing = providerRepository.findByOrganizationId(orgId);
        byte[] secret = clientSecret != null ? cipher.encrypt(clientSecret)
                : existing.filter(e -> clientId.equals(e.getClientId())).map(OrgSsoProviderEntity::getClientSecretEncrypted).orElse(null);
        if (secret == null) {
            throw new IllegalArgumentException("config.clientSecret is required");
        }

        OidcProviderMetadata metadata = resolveMetadata(issuer, cfg);
        String regId = registrationId(org.getSlug(), kind);
        Instant now = Instant.now();
        OrgSsoProviderEntity entity = existing.orElseGet(() -> OrgSsoProviderEntity.builder()
                .organizationId(orgId).createdAt(now).build());
        String previousRegId = entity.getRegistrationId();
        entity.setRegistrationId(regId);
        entity.setKind(kind);
        entity.setIssuer(metadata.issuer());
        entity.setClientId(clientId);
        entity.setClientSecretEncrypted(secret);
        entity.setDomains(normalizeDomains(domains, existing.map(e -> Arrays.asList(e.getDomains())).orElse(null), org));
        entity.setEnabled(enabled == null ? existing.map(OrgSsoProviderEntity::isEnabled).orElse(true) : enabled);
        entity.setConfig(objectMapper.valueToTree(metadata));
        entity.setUpdatedAt(now);
        OrgSsoProviderEntity saved = providerRepository.save(entity);
        clientRegistrations.evict(previousRegId);
        clientRegistrations.evict(regId);

        SsoConfigSummary summary = toSummary(org, saved);
        // Non-secret summary only - never the request's config map (it carries the client secret).
        auditService.record(ActorType.USER, actorPrincipal, "CONFIGURE", "SsoConfig", saved.getId(),
                null, objectMapper.valueToTree(Map.of("registrationId", regId, "kind", kind,
                        "issuer", metadata.issuer(), "clientId", clientId, "enabled", saved.isEnabled())),
                null, null, orgId, null, null);
        return summary;
    }

    public SsoConfigSummary getConfig(UUID orgId) {
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new NoSuchElementException("No organization " + orgId));
        return toSummary(org, providerRepository.findByOrganizationId(orgId).orElse(null));
    }

    /** Login target for {@code /auth/sso/{orgSlug}}, when the org has an enabled OIDC provider. */
    public Optional<SsoLoginTarget> findLoginTargetBySlug(String orgSlug) {
        return organizationRepository.findBySlug(orgSlug).flatMap(org -> providerRepository.findByOrganizationId(org.getId())
                .filter(p -> p.isEnabled() && "OIDC".equals(p.getKind()))
                .map(p -> new SsoLoginTarget(org.getId(), org.getSlug(), p.getRegistrationId(), p.getKind())));
    }

    /** Home-realm discovery: provider whose {@code domains} contains the email's domain. */
    public Optional<SsoLoginTarget> findLoginTargetByEmail(String email) {
        if (email == null || email.lastIndexOf('@') < 0 || email.endsWith("@")) {
            return Optional.empty();
        }
        String domain = email.substring(email.lastIndexOf('@') + 1).trim().toLowerCase(Locale.ROOT);
        return providerRepository.findEnabledByDomain(domain).stream()
                .filter(p -> "OIDC".equals(p.getKind()))
                .findFirst()
                .flatMap(p -> organizationRepository.findById(p.getOrganizationId())
                        .map(org -> new SsoLoginTarget(org.getId(), org.getSlug(), p.getRegistrationId(), p.getKind())));
    }

    private OidcProviderMetadata resolveMetadata(String issuer, Map<String, Object> cfg) {
        List<String> scopes = scopes(cfg.get("scopes"));
        String backchannel = str(cfg, "backchannelBaseUrl");
        String authorizationUrl = str(cfg, "authorizationUrl");
        String tokenUrl = str(cfg, "tokenUrl");
        String userInfoUrl = str(cfg, "userInfoUrl");
        String jwksUrl = str(cfg, "jwksUrl");
        OidcProviderMetadata discovered = null;
        if (authorizationUrl == null || tokenUrl == null || jwksUrl == null) {
            try {
                discovered = discoveryClient.discover(issuer, backchannel, scopes);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("OIDC discovery failed for issuer " + issuer
                        + (backchannel != null ? " (via " + backchannel + ")" : "") + ": " + e.getMessage()
                        + ". Set backchannelBaseUrl if the backend reaches the IdP on another host, or give"
                        + " authorizationUrl/tokenUrl/jwksUrl explicitly.");
            }
        }
        OidcProviderMetadata m = new OidcProviderMetadata(
                discovered != null ? discovered.issuer() : issuer,
                authorizationUrl != null ? authorizationUrl : discovered.authorizationUri(),
                tokenUrl != null ? tokenUrl : discovered.tokenUri(),
                userInfoUrl != null ? userInfoUrl : discovered != null ? discovered.userInfoUri() : null,
                jwksUrl != null ? jwksUrl : discovered.jwkSetUri(),
                scopes,
                backchannel);
        if (m.authorizationUri() == null || m.tokenUri() == null || m.jwkSetUri() == null) {
            throw new IllegalArgumentException("Could not determine authorization/token/JWKS endpoints for " + issuer);
        }
        return m;
    }

    private SsoConfigSummary toSummary(OrganizationEntity org, OrgSsoProviderEntity p) {
        String oidcReg = registrationId(org.getSlug(), "OIDC");
        String samlReg = registrationId(org.getSlug(), "SAML");
        SsoConfigSummary.ServiceProvider sp = new SsoConfigSummary.ServiceProvider(
                new SsoConfigSummary.Oidc(oidcReg, publicBaseUrl + "/login/oauth2/code/" + oidcReg,
                        p != null ? metadata(p).scopes() : DEFAULT_SCOPES),
                new SsoConfigSummary.Saml(samlReg, publicBaseUrl + "/saml2/service-provider-metadata/" + samlReg,
                        publicBaseUrl + "/login/saml2/sso/" + samlReg,
                        publicBaseUrl + "/saml2/service-provider-metadata/" + samlReg, false));
        if (p == null) {
            return new SsoConfigSummary(false, null, null, null, null, false, null, null, false,
                    org.getDomain() != null ? List.of(org.getDomain().toLowerCase(Locale.ROOT)) : List.of(),
                    null, null, "/auth/sso/" + org.getSlug(), sp, null);
        }
        OidcProviderMetadata m = metadata(p);
        return new SsoConfigSummary(true, p.getRegistrationId(), p.getKind().toLowerCase(Locale.ROOT), p.getKind(),
                p.getRegistrationId(), p.isEnabled(), p.getIssuer(), p.getClientId(), p.getClientSecretEncrypted() != null,
                List.of(p.getDomains()),
                new SsoConfigSummary.Endpoints(m.authorizationUri(), m.tokenUri(), m.userInfoUri(), m.jwkSetUri()),
                m.backchannelBaseUrl(), "/auth/sso/" + org.getSlug(), sp, p.getUpdatedAt());
    }

    private OidcProviderMetadata metadata(OrgSsoProviderEntity p) {
        try {
            return objectMapper.treeToValue(p.getConfig(), OidcProviderMetadata.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unreadable SSO provider config for " + p.getRegistrationId(), e);
        }
    }

    private static String[] normalizeDomains(List<String> requested, List<String> previous, OrganizationEntity org) {
        List<String> source = requested != null ? requested : previous;
        Set<String> out = new LinkedHashSet<>();
        if (source == null || source.isEmpty()) {
            if (org.getDomain() != null) {
                out.add(org.getDomain());
            }
        } else {
            out.addAll(source);
        }
        List<String> cleaned = new ArrayList<>();
        for (String d : out) {
            if (d != null && !d.isBlank()) {
                String v = d.trim().toLowerCase(Locale.ROOT);
                if (v.startsWith("@")) {
                    v = v.substring(1);
                }
                if (!cleaned.contains(v)) {
                    cleaned.add(v);
                }
            }
        }
        return cleaned.toArray(String[]::new);
    }

    private static List<String> scopes(Object raw) {
        List<String> scopes = new ArrayList<>();
        if (raw instanceof List<?> list) {
            list.forEach(s -> scopes.add(String.valueOf(s).trim()));
        } else if (raw instanceof String s && !s.isBlank()) {
            scopes.addAll(Arrays.asList(s.split("[,\\s]+")));
        }
        scopes.removeIf(String::isBlank);
        if (scopes.isEmpty()) {
            return DEFAULT_SCOPES;
        }
        if (!scopes.contains("openid")) {
            scopes.add(0, "openid");
        }
        return List.copyOf(scopes);
    }

    private static String str(Map<String, Object> cfg, String key) {
        Object v = cfg.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

}
