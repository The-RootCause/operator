package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.identity.OrgSsoConfigService;
import com.platform.application.identity.SsoConfigSummary;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Org SSO provider configuration (OWNER only). Backed by {@code org_sso_providers}; full request /
 * response contract on {@link OrgSsoConfigService} and {@link SsoConfigSummary}. Never returns the
 * client secret ({@code clientSecretSet} says whether one is stored).
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/sso-config")
@PreAuthorize("@orgAccess.atLeast('OWNER')")
public class SsoConfigController {

    private final OrgSsoConfigService orgSsoConfigService;

    public SsoConfigController(OrgSsoConfigService orgSsoConfigService) {
        this.orgSsoConfigService = orgSsoConfigService;
    }

    /**
     * @param providerId {@code "oidc"|"saml"} (legacy name); {@code kind} ({@code OIDC|SAML}) is accepted too
     * @param domains    email domains routed to this provider by {@code /auth/sso-discovery}; default = org domain
     * @param enabled    default true
     */
    public record SsoConfigRequest(String providerId, String kind, Map<String, Object> config,
                                   List<String> domains, Boolean enabled) {
    }

    @PutMapping
    public SsoConfigSummary configure(
            @PathVariable UUID orgId, @RequestBody SsoConfigRequest request, Authentication authentication) {
        String kind = request.kind() != null ? request.kind() : request.providerId();
        return orgSsoConfigService.configure(orgId, kind, request.config(), request.domains(), request.enabled(),
                AuthenticatedPrincipals.principalId(authentication));
    }

    @GetMapping
    public SsoConfigSummary get(@PathVariable UUID orgId) {
        return orgSsoConfigService.getConfig(orgId);
    }
}
