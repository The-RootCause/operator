package com.platform.application.org;

import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.UserAccountService;
import com.platform.persistence.jpa.entity.OrganizationEntity;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * Thin read/create pass-through over {@code organizations}, for {@code platform-api}'s controllers.
 *
 * <p><b>Membership-filtered listing</b>: {@link #listForUser} returns only the orgs the caller is a
 * member of ({@code organization_members}).
 *
 * <p><b>Auto-join by email domain</b>: {@link #autoJoinByEmailDomain} is the fallback for a caller
 * with zero memberships — if their email is trusted (verified, or vouched for by an SSO IdP) and its
 * domain matches an org's {@code domain} (case-insensitive), they become a plain {@code MEMBER}
 * (never an admin). No match means no action; this never auto-creates an organization.
 */
@Service
public class OrganizationService {

    private final OrganizationRepository organizationRepository;
    private final MembershipService membershipService;
    private final UserAccountService userAccountService;

    public OrganizationService(
            OrganizationRepository organizationRepository,
            MembershipService membershipService,
            UserAccountService userAccountService) {
        this.organizationRepository = organizationRepository;
        this.membershipService = membershipService;
        this.userAccountService = userAccountService;
    }

    /** Only the orgs the user is a member of. */
    public List<OrganizationSummary> listForUser(UUID userId) {
        return membershipService.memberships(userId).stream()
                .map(m -> organizationRepository.findById(m.orgId()))
                .flatMap(Optional::stream)
                .map(OrganizationService::toSummary)
                .toList();
    }

    public Optional<OrganizationSummary> findBySlug(String slug) {
        return organizationRepository.findBySlug(slug).map(OrganizationService::toSummary);
    }

    /** The org whose {@code domain} matches {@code email}'s domain (case-insensitive), if any. */
    public Optional<OrganizationSummary> findByEmailDomain(String email) {
        String domain = extractDomain(email);
        return domain == null ? Optional.empty()
                : organizationRepository.findByDomainIgnoreCase(domain).map(OrganizationService::toSummary);
    }

    public Optional<OrganizationSummary> get(UUID id) {
        return organizationRepository.findById(id).map(OrganizationService::toSummary);
    }

    /** Creates the org; {@code creatorUserId} (nullable) becomes its {@code OWNER}. */
    @Transactional
    public OrganizationSummary create(String name, String slug, String domain, UUID creatorUserId) {
        OrganizationEntity entity = OrganizationEntity.builder()
                .name(name)
                .slug(slug)
                .domain(normalizeDomain(domain))
                .createdAt(Instant.now())
                .build();
        OrganizationEntity saved = organizationRepository.save(entity);
        if (creatorUserId != null) {
            membershipService.ensureMember(saved.getId(), creatorUserId, OrgRole.OWNER);
        }
        return toSummary(saved);
    }

    /**
     * Partial update: only {@code domain} is settable today (see root {@code CLAUDE.md}'s "Org
     * domain — not editable after creation" gap). Passing {@code null}/blank clears the domain,
     * same normalization {@link #create} already applies. Throws {@link NoSuchElementException}
     * (→ 404 via {@code GlobalExceptionHandler}) if {@code orgId} doesn't exist. A duplicate domain
     * surfaces as a raw {@code DataIntegrityViolationException} from {@code save} (the {@code
     * organizations.domain} UNIQUE constraint) — deliberately left uncaught here; {@code
     * OrganizationController#update} translates it to a clean 409, not this layer.
     */
    public OrganizationSummary updateDomain(UUID orgId, String domain) {
        OrganizationEntity entity = organizationRepository.findById(orgId)
                .orElseThrow(() -> new NoSuchElementException("Organization not found: " + orgId));
        entity.setDomain(normalizeDomain(domain));
        OrganizationEntity saved = organizationRepository.save(entity);
        return toSummary(saved);
    }

    /**
     * Looks up an organization whose {@code domain} matches {@code email}'s domain and, if found and
     * the user's email is trusted ({@link UserAccountService#hasTrustedEmail}), adds the user as a
     * plain {@code MEMBER}. Returns empty (no side effect) otherwise.
     */
    @Transactional
    public Optional<OrganizationSummary> autoJoinByEmailDomain(String email, UUID userId) {
        String domain = extractDomain(email);
        if (domain == null || userId == null) {
            return Optional.empty();
        }
        Optional<OrganizationEntity> match = organizationRepository.findByDomainIgnoreCase(domain);
        if (match.isEmpty() || !userAccountService.hasTrustedEmail(userId)) {
            return Optional.empty();
        }
        OrganizationEntity org = match.get();
        membershipService.ensureMember(org.getId(), userId, OrgRole.MEMBER);
        return Optional.of(toSummary(org));
    }

    private static String extractDomain(String email) {
        if (email == null) {
            return null;
        }
        int at = email.lastIndexOf('@');
        if (at < 0 || at == email.length() - 1) {
            return null;
        }
        return email.substring(at + 1);
    }

    private static String normalizeDomain(String domain) {
        return (domain == null || domain.isBlank()) ? null : domain.trim();
    }

    private static OrganizationSummary toSummary(OrganizationEntity entity) {
        return new OrganizationSummary(entity.getId(), entity.getName(), entity.getSlug(), entity.getDomain());
    }
}
