package com.platform.api.controller;

import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers {@link OrganizationController#update} — the new {@code PATCH /api/v1/orgs/{orgId}}
 * partial-update endpoint added for root {@code CLAUDE.md}'s "Org domain — not editable after
 * creation" gap. Two things matter here: the happy path actually calls through with the request
 * body's domain, and a duplicate-domain conflict ({@link DataIntegrityViolationException}, what the
 * real {@code organizations.domain} UNIQUE constraint raises — see
 * {@code OrganizationDomainUniqueConstraintIT} in platform-persistence, and
 * {@code OrganizationServiceTest#updateDomain_duplicateDomain_propagatesDataIntegrityViolation}
 * for the service-layer half of this) surfaces as a clean 409, never {@code
 * GlobalExceptionHandler}'s generic 500 catch-all.
 */
class OrganizationControllerTest {

    private OrganizationService organizationService;
    private OrganizationController controller;

    @BeforeEach
    void setUp() {
        organizationService = mock(OrganizationService.class);
        controller = new OrganizationController(organizationService);
    }

    @Test
    void update_success_returnsUpdatedSummary() {
        UUID orgId = UUID.randomUUID();
        OrganizationSummary updated = new OrganizationSummary(orgId, "Acme", "acme-dev", "acme.com");
        when(organizationService.updateDomain(orgId, "acme.com")).thenReturn(updated);

        ResponseEntity<Object> response =
                controller.update(orgId, new OrganizationController.UpdateOrganizationRequest("acme.com"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(updated, response.getBody());
    }

    @Test
    void update_duplicateDomain_returnsConflictNot500() {
        UUID orgId = UUID.randomUUID();
        when(organizationService.updateDomain(eq(orgId), any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

        ResponseEntity<Object> response =
                controller.update(orgId, new OrganizationController.UpdateOrganizationRequest("acme.com"));

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals("DOMAIN_ALREADY_IN_USE", body.get("errorCode"));
    }
}
