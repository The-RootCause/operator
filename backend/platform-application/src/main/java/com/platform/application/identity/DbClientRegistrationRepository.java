package com.platform.application.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.OrgSsoProviderEntity;
import com.platform.persistence.jpa.repository.OrgSsoProviderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DB-backed {@link ClientRegistrationRepository}: one OAuth2/OIDC client registration per org SSO
 * provider row ({@code org_sso_providers}, kind {@code OIDC}, enabled). Built from the metadata
 * discovered at save time (no network call per login) and cached briefly; {@link #evict} is called
 * on every save so changes apply immediately on this instance (other instances within the TTL).
 */
@Component
public class DbClientRegistrationRepository implements ClientRegistrationRepository {

    private static final Logger log = LoggerFactory.getLogger(DbClientRegistrationRepository.class);
    private static final Duration TTL = Duration.ofSeconds(60);

    private record Cached(Optional<ClientRegistration> registration, Instant loadedAt) {
    }

    private final OrgSsoProviderRepository providerRepository;
    private final AesGcmCipher cipher;
    private final ObjectMapper objectMapper;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public DbClientRegistrationRepository(OrgSsoProviderRepository providerRepository, AesGcmCipher cipher,
                                          ObjectMapper objectMapper) {
        this.providerRepository = providerRepository;
        this.cipher = cipher;
        this.objectMapper = objectMapper;
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        if (registrationId == null) {
            return null;
        }
        Cached cached = cache.get(registrationId);
        if (cached == null || cached.loadedAt().plus(TTL).isBefore(Instant.now())) {
            cached = new Cached(load(registrationId), Instant.now());
            cache.put(registrationId, cached);
        }
        return cached.registration().orElse(null);
    }

    public void evict(String registrationId) {
        if (registrationId != null) {
            cache.remove(registrationId);
        }
    }

    private Optional<ClientRegistration> load(String registrationId) {
        return providerRepository.findByRegistrationId(registrationId)
                .filter(p -> p.isEnabled() && "OIDC".equals(p.getKind()))
                .flatMap(this::toRegistration);
    }

    private Optional<ClientRegistration> toRegistration(OrgSsoProviderEntity p) {
        try {
            OidcProviderMetadata m = objectMapper.treeToValue(p.getConfig(), OidcProviderMetadata.class);
            return Optional.of(ClientRegistration.withRegistrationId(p.getRegistrationId())
                    .clientId(p.getClientId())
                    .clientSecret(p.getClientSecretEncrypted() == null ? null : cipher.decrypt(p.getClientSecretEncrypted()))
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope(m.scopes())
                    .issuerUri(m.issuer())
                    .authorizationUri(m.authorizationUri())
                    .tokenUri(m.tokenUri())
                    .userInfoUri(m.userInfoUri())
                    .jwkSetUri(m.jwkSetUri())
                    .userNameAttributeName(IdTokenClaimNames.SUB)
                    .clientName(p.getRegistrationId())
                    .build());
        } catch (Exception e) {
            log.error("SSO provider {} has unusable stored config; ignoring it", p.getRegistrationId(), e);
            return Optional.empty();
        }
    }
}
