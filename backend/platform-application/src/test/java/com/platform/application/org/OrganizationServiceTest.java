package com.platform.application.org;

import com.platform.application.identity.Membership;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.UserAccountService;
import com.platform.persistence.jpa.entity.OrganizationEntity;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers (1) {@link OrganizationService#listForUser} (membership-filtered listing) and (2) {@link
 * OrganizationService#autoJoinByEmailDomain} — both its domain-match-found and
 * domain-match-not-found branches. Mocks every collaborator, no Spring context / embedded Postgres
 * — same convention {@code EnvironmentServiceTest} documents.
 */
class OrganizationServiceTest {

    private OrganizationRepository organizationRepository;
    private MembershipService membershipService;
    private UserAccountService userAccountService;
    private OrganizationService service;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        organizationRepository = mock(OrganizationRepository.class);
        membershipService = mock(MembershipService.class);
        userAccountService = mock(UserAccountService.class);
        service = new OrganizationService(organizationRepository, membershipService, userAccountService);
    }

    private static OrganizationEntity org(String slug, String domain) {
        return OrganizationEntity.builder()
                .id(UUID.randomUUID())
                .name(slug)
                .slug(slug)
                .domain(domain)
                .createdAt(Instant.now())
                .build();
    }

    // --- listForUser ---------------------------------------------------------------------

    @Test
    void listForUser_returnsOnlyMemberOrgs() {
        OrganizationEntity acme = org("acme-dev", "acme.example.com");
        when(membershipService.memberships(userId)).thenReturn(List.of(
                new Membership(acme.getId(), "acme-dev", "acme-dev", OrgRole.OWNER)));
        when(organizationRepository.findById(acme.getId())).thenReturn(Optional.of(acme));

        List<OrganizationSummary> result = service.listForUser(userId);

        assertEquals(1, result.size());
        assertEquals("acme-dev", result.get(0).slug());
    }

    @Test
    void listForUser_noMemberships_returnsEmpty() {
        when(membershipService.memberships(userId)).thenReturn(List.of());
        assertTrue(service.listForUser(userId).isEmpty());
    }

    // --- autoJoinByEmailDomain -------------------------------------------------------------

    @Test
    void autoJoin_domainMatchFound_addsMemberAndReturnsOrg() {
        OrganizationEntity acme = org("acme-dev", "acme.example.com");
        when(organizationRepository.findByDomainIgnoreCase("acme.example.com")).thenReturn(Optional.of(acme));

        when(userAccountService.hasTrustedEmail(userId)).thenReturn(true);

        Optional<OrganizationSummary> result = service.autoJoinByEmailDomain("new.hire@acme.example.com", userId);

        assertTrue(result.isPresent());
        assertEquals(acme.getId(), result.get().id());
        verify(membershipService).ensureMember(acme.getId(), userId, OrgRole.MEMBER);
    }

    @Test
    void autoJoin_unverifiedEmail_neverAddsMember() {
        OrganizationEntity acme = org("acme-dev", "acme.example.com");
        when(organizationRepository.findByDomainIgnoreCase("acme.example.com")).thenReturn(Optional.of(acme));
        when(userAccountService.hasTrustedEmail(userId)).thenReturn(false);

        assertTrue(service.autoJoinByEmailDomain("new.hire@acme.example.com", userId).isEmpty());
        verify(membershipService, never()).ensureMember(any(), any(), any());
    }

    @Test
    void autoJoin_noDomainMatch_returnsEmptyAndNeverAddsMember() {
        when(organizationRepository.findByDomainIgnoreCase("unknown.example.com")).thenReturn(Optional.empty());

        Optional<OrganizationSummary> result = service.autoJoinByEmailDomain("someone@unknown.example.com", userId);

        assertTrue(result.isEmpty());
        verify(membershipService, never()).ensureMember(any(), any(), any());
    }

    @Test
    void autoJoin_malformedEmail_returnsEmptyWithoutRepositoryLookup() {
        Optional<OrganizationSummary> result = service.autoJoinByEmailDomain("not-an-email", userId);

        assertTrue(result.isEmpty());
        verify(organizationRepository, never()).findByDomainIgnoreCase(any());
        verify(membershipService, never()).ensureMember(any(), any(), any());
    }

    @Test
    void autoJoin_nullEmail_returnsEmpty() {
        Optional<OrganizationSummary> result = service.autoJoinByEmailDomain(null, userId);

        assertTrue(result.isEmpty());
        verify(membershipService, never()).ensureMember(any(), any(), any());
    }

    // --- updateDomain ----------------------------------------------------------------------

    @Test
    void updateDomain_existingOrg_savesNormalizedDomainAndReturnsSummary() {
        OrganizationEntity acme = org("acme-dev", "old-domain.example.com");
        when(organizationRepository.findById(acme.getId())).thenReturn(Optional.of(acme));
        when(organizationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        OrganizationSummary result = service.updateDomain(acme.getId(), "  acme.example.com  ");

        assertEquals("acme.example.com", result.domain());
        assertEquals("acme.example.com", acme.getDomain());
    }

    @Test
    void updateDomain_blankDomain_clearsIt() {
        OrganizationEntity acme = org("acme-dev", "acme.example.com");
        when(organizationRepository.findById(acme.getId())).thenReturn(Optional.of(acme));
        when(organizationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        OrganizationSummary result = service.updateDomain(acme.getId(), "   ");

        assertNull(result.domain());
    }

    @Test
    void updateDomain_unknownOrg_throwsNoSuchElement() {
        UUID missingId = UUID.randomUUID();
        when(organizationRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.updateDomain(missingId, "acme.example.com"));
        verify(organizationRepository, never()).save(any());
    }

    /**
     * Simulates org B trying to claim org A's already-in-use domain: the repository (standing in
     * for the real {@code organizations.domain} UNIQUE constraint, see
     * {@code OrganizationDomainUniqueConstraintIT} in platform-persistence for the real DB-level
     * proof) rejects the save with {@link DataIntegrityViolationException}. This service layer lets
     * it propagate uncaught — {@code OrganizationController#update} is responsible for turning it
     * into a clean 409 instead of a raw 500.
     */
    @Test
    void updateDomain_duplicateDomain_propagatesDataIntegrityViolation() {
        OrganizationEntity orgB = org("org-b", "org-b.com");
        when(organizationRepository.findById(orgB.getId())).thenReturn(Optional.of(orgB));
        when(organizationRepository.save(any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

        assertThrows(DataIntegrityViolationException.class, () -> service.updateDomain(orgB.getId(), "acme.example.com"));
    }
}
