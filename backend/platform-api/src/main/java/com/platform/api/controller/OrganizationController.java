package com.platform.api.controller;

import com.platform.api.web.NotFound;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Thin pass-through to {@link OrganizationService}. */
@RestController
@RequestMapping("/api/v1/orgs")
public class OrganizationController {

    private final OrganizationService organizationService;

    public OrganizationController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    /** Only the orgs the caller is a member of ({@code organization_members}). */
    @GetMapping
    public List<OrganizationSummary> list(Authentication authentication) {
        return AuthenticatedPrincipals.userId(authentication)
                .map(organizationService::listForUser)
                .orElse(List.of());
    }

    @GetMapping("/{orgId}")
    public ResponseEntity<OrganizationSummary> get(@PathVariable UUID orgId) {
        return organizationService.get(orgId).map(ResponseEntity::ok).orElseThrow(() -> NotFound.of("Organization", orgId));
    }

    public record CreateOrganizationRequest(String name, String slug, String domain) {
    }

    /** Any signed-in user may create an org; they become its {@code OWNER}. */
    @PostMapping
    public ResponseEntity<OrganizationSummary> create(@RequestBody CreateOrganizationRequest request,
                                                      Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED).body(organizationService.create(
                request.name(), request.slug(), request.domain(), AuthenticatedPrincipals.userId(authentication).orElse(null)));
    }

    public record UpdateOrganizationRequest(String domain) {
    }

    /**
     * Partial update — only {@code domain} is settable (see root {@code CLAUDE.md}'s "Org domain —
     * not editable after creation" gap: this was previously set only at {@link #create} time with no
     * self-service fix for a typo'd/missing domain). {@code PATCH}, not {@code PUT}, matching this
     * codebase's existing partial-update convention ({@code PATCH /api/v1/conversations/{id}/metadata}).
     *
     * <p>A duplicate domain (the {@code organizations.domain} UNIQUE constraint) is caught here —
     * not in {@code GlobalExceptionHandler} — and mapped to a clean 409 instead of letting it fall
     * through to that handler's generic 500 catch-all, which would otherwise be the only outcome
     * since {@code DataIntegrityViolationException} has no existing mapping anywhere in this codebase.
     * Deliberately scoped to just this endpoint rather than a new global handler.
     */
    @PatchMapping("/{orgId}")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<Object> update(@PathVariable UUID orgId, @RequestBody UpdateOrganizationRequest request) {
        try {
            return ResponseEntity.ok(organizationService.updateDomain(orgId, request.domain()));
        } catch (DataIntegrityViolationException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "errorCode", "DOMAIN_ALREADY_IN_USE",
                    "message", "Another organization is already using this domain."));
        }
    }

    public record AutoJoinResponse(boolean joined, OrganizationSummary organization) {
    }

    /**
     * Silent auto-join by email domain — the frontend's dead-end-avoidance path (root CLAUDE.md's
     * "What to build" §3/§4): called when {@link #list} came back empty. No-ops (returns {@code
     * {joined: false}}) if the caller already belongs to at least one org (nothing to join, and we
     * never want to reassign an existing member), or if no organization's {@code domain} matches
     * the caller's email domain, or the caller's email isn't verified/SSO-sourced. Never creates a
     * new organization.
     */
    @PostMapping("/auto-join")
    public ResponseEntity<AutoJoinResponse> autoJoin(Authentication authentication) {
        Optional<UUID> userId = AuthenticatedPrincipals.userId(authentication);
        if (userId.isEmpty() || !organizationService.listForUser(userId.get()).isEmpty()) {
            return ResponseEntity.ok(new AutoJoinResponse(false, null));
        }
        String email = AuthenticatedPrincipals.email(authentication);
        Optional<OrganizationSummary> joined = organizationService.autoJoinByEmailDomain(email, userId.get());
        return ResponseEntity.ok(new AutoJoinResponse(joined.isPresent(), joined.orElse(null)));
    }
}
