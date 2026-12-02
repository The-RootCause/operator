package com.platform.api.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.org.GitHubAppConfigService;
import com.platform.application.org.GitHubAppConfigSummary;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Lets a self-hoster configure their own org-scoped GitHub App (App id, private key, webhook
 * secret) instead of relying solely on the platform-wide App from env vars. Mirrors {@link
 * EnvironmentVariableController}'s masking discipline: {@code GET} never returns the real private
 * key/webhook secret, only whether one is configured plus the (non-secret) App id and timestamps;
 * {@code PUT} treats an omitted/null private-key or webhook-secret field as "leave unchanged" on
 * an update (see {@link GitHubAppConfigService}'s javadoc for the full semantics). Do not add
 * a response type or log statement to this controller that exposes either secret field.
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/github-app-config")
public class GitHubAppConfigController {

    private final GitHubAppConfigService gitHubAppConfigService;

    public GitHubAppConfigController(GitHubAppConfigService gitHubAppConfigService) {
        this.gitHubAppConfigService = gitHubAppConfigService;
    }

    /** Always 200: an org with no App of its own gets {@code configured: false}, not a 404. */
    @GetMapping
    public GitHubAppConfigSummary get(@PathVariable UUID orgId) {
        return gitHubAppConfigService.get(orgId);
    }

    /** {@code privateKeyPem}/{@code webhookSecret} of {@code null} mean "keep the currently
     * stored value" on an update — see class javadoc. Both are required the first time an
     * organization configures its App. */
    public record GitHubAppConfigRequest(String appId, String privateKeyPem, String webhookSecret) {
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping
    public GitHubAppConfigSummary update(
            @PathVariable UUID orgId, @RequestBody GitHubAppConfigRequest request, Authentication authentication) {
        return gitHubAppConfigService.upsert(
                orgId, request.appId(), request.privateKeyPem(), request.webhookSecret(),
                AuthenticatedPrincipals.principalId(authentication));
    }
}
