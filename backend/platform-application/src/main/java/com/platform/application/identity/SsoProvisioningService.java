package com.platform.application.identity;

import com.platform.persistence.jpa.entity.OrgSsoProviderEntity;
import com.platform.persistence.jpa.entity.OrganizationEntity;
import com.platform.persistence.jpa.entity.UserEntity;
import com.platform.persistence.jpa.entity.UserIdentityEntity;
import com.platform.persistence.jpa.repository.OrgSsoProviderRepository;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import com.platform.persistence.jpa.repository.UserIdentityRepository;
import com.platform.persistence.jpa.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Just-in-time provisioning for federated (SSO) logins, shared by every SSO protocol:
 * <ol>
 *   <li>known (registration id, subject) in {@code user_identities} → that user;</li>
 *   <li>else an existing user with the same email is LINKED only if the IdP says the email is
 *       verified AND its domain belongs to the org (provider {@code domains} or
 *       {@code organizations.domain}) — otherwise the login is refused ({@link SsoProvisioningException}),
 *       so an IdP can't take over an unrelated account by asserting its email;</li>
 *   <li>else a new SSO-only user (no password) is created;</li>
 * </ol>
 * then the user is ensured to be at least {@code MEMBER} of the provider's org.
 */
@Service
public class SsoProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(SsoProvisioningService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Refused federated login; {@code code} becomes the OAuth2 error code (→ {@code /login?error=sso_failed}). */
    public static class SsoProvisioningException extends RuntimeException {
        private final String code;

        public SsoProvisioningException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** The provisioned user + the org it was ensured into. */
    public record ProvisionedUser(PlatformUser user, String orgSlug) {
    }

    private final OrgSsoProviderRepository providerRepository;
    private final OrganizationRepository organizationRepository;
    private final UserRepository userRepository;
    private final UserIdentityRepository identityRepository;
    private final MembershipService membershipService;

    public SsoProvisioningService(OrgSsoProviderRepository providerRepository, OrganizationRepository organizationRepository,
                                  UserRepository userRepository, UserIdentityRepository identityRepository,
                                  MembershipService membershipService) {
        this.providerRepository = providerRepository;
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.identityRepository = identityRepository;
        this.membershipService = membershipService;
    }

    @Transactional
    public ProvisionedUser provision(String registrationId, String subject, String email, boolean emailVerified,
                                     String displayName, String preferredUsername) {
        OrgSsoProviderEntity provider = providerRepository.findByRegistrationId(registrationId)
                .filter(OrgSsoProviderEntity::isEnabled)
                .orElseThrow(() -> new SsoProvisioningException("sso_not_configured", "Unknown SSO provider " + registrationId));
        OrganizationEntity org = organizationRepository.findById(provider.getOrganizationId())
                .orElseThrow(() -> new SsoProvisioningException("sso_not_configured", "SSO provider without org"));
        if (subject == null || subject.isBlank()) {
            throw new SsoProvisioningException("invalid_user", "IdP returned no subject");
        }
        String normalizedEmail = UserAccountService.normalize(email);
        Instant now = Instant.now();

        Optional<UserIdentityEntity> identity = identityRepository.findByProviderRegistrationIdAndSubject(registrationId, subject);
        UserEntity user;
        if (identity.isPresent()) {
            user = userRepository.findById(identity.get().getUserId())
                    .orElseThrow(() -> new SsoProvisioningException("invalid_user", "Linked user vanished"));
            identity.get().setLastLoginAt(now);
        } else {
            if (normalizedEmail == null || !normalizedEmail.contains("@")) {
                throw new SsoProvisioningException("email_required", "IdP returned no email address");
            }
            Optional<UserEntity> byEmail = userRepository.findByEmailIgnoreCase(normalizedEmail);
            if (byEmail.isPresent()) {
                if (!emailVerified || !domainBelongsToOrg(normalizedEmail, provider, org)) {
                    log.warn("Refusing SSO link of {} via {}: verified={}, domain match={}", normalizedEmail,
                            registrationId, emailVerified, domainBelongsToOrg(normalizedEmail, provider, org));
                    throw new SsoProvisioningException("account_conflict",
                            "An account with this email already exists and can't be linked automatically");
                }
                user = byEmail.get();
                if (!user.isEmailVerified()) {
                    user.setEmailVerified(true);
                }
            } else {
                user = userRepository.save(UserEntity.builder()
                        .email(normalizedEmail)
                        .username(uniqueUsername(preferredUsername, normalizedEmail))
                        .displayName(displayName)
                        .passwordHash(null)
                        .enabled(true)
                        .emailVerified(emailVerified)
                        .createdAt(now)
                        .build());
                log.info("SSO JIT: created user {} via {}", user.getId(), registrationId);
            }
            identityRepository.save(UserIdentityEntity.builder()
                    .userId(user.getId()).providerRegistrationId(registrationId).subject(subject)
                    .email(normalizedEmail).createdAt(now).lastLoginAt(now).build());
        }
        if (!user.isEnabled()) {
            throw new SsoProvisioningException("account_disabled", "Account disabled");
        }
        user.setLastLoginAt(now);
        membershipService.ensureMember(org.getId(), user.getId(), OrgRole.MEMBER);
        return new ProvisionedUser(UserAccountService.toView(user), org.getSlug());
    }

    private static boolean domainBelongsToOrg(String email, OrgSsoProviderEntity provider, OrganizationEntity org) {
        String domain = email.substring(email.lastIndexOf('@') + 1);
        Set<String> domains = new HashSet<>();
        if (provider.getDomains() != null) {
            Arrays.stream(provider.getDomains()).map(d -> d.toLowerCase(Locale.ROOT)).forEach(domains::add);
        }
        if (org.getDomain() != null) {
            domains.add(org.getDomain().toLowerCase(Locale.ROOT));
        }
        return domains.contains(domain);
    }

    private String uniqueUsername(String preferred, String email) {
        String base = preferred != null && !preferred.isBlank() ? preferred : email.substring(0, email.indexOf('@'));
        base = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
        if (base.isBlank()) {
            base = "user";
        }
        String candidate = base;
        while (userRepository.existsByUsernameIgnoreCase(candidate)) {
            candidate = base + "-" + Integer.toString(1000 + RANDOM.nextInt(9000));
        }
        return candidate;
    }
}
