package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.handoff.HandoffIntegrationService;
import com.platform.application.handoff.HandoffIntegrationService.HandoffIntegrationInput;
import com.platform.application.handoff.HandoffIntegrationService.IssuedHandoffIntegration;
import com.platform.application.handoff.HandoffIntegrationSummary;
import com.platform.application.handoff.HandoffIntegrationTester;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Per-project custom human-handoff integrations (Voiceflow-compatible). MEMBER reads; ADMIN writes,
 * rotates and tests. The bearer token is write-only; the inbound webhook secret is returned only by
 * create and rotate-secret ({@code inboundSecret}). See {@code backend/CLAUDE.md} "Human handoff".
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/handoff-integrations")
@Tag(name = "Human handoff", description = "Custom human-handoff service integrations")
public class HandoffIntegrationController {

    private final HandoffIntegrationService service;
    private final HandoffIntegrationTester tester;

    public HandoffIntegrationController(HandoffIntegrationService service, HandoffIntegrationTester tester) {
        this.service = service;
        this.tester = tester;
    }

    /** Create/update body. {@code bearerToken}: on update {@code null} keeps it, {@code ""} clears it. */
    public record HandoffIntegrationRequest(String name, String baseUrl, String bearerToken, String defaultQueueId,
                                            Boolean enabled) {
        HandoffIntegrationInput toInput() {
            return new HandoffIntegrationInput(name, baseUrl, bearerToken, defaultQueueId, enabled);
        }
    }

    /** The summary plus the inbound webhook secret — shown exactly once. */
    public record IssuedResponse(HandoffIntegrationSummary integration, String inboundSecret) {
        static IssuedResponse of(IssuedHandoffIntegration issued) {
            return new IssuedResponse(issued.summary(), issued.inboundSecret());
        }
    }

    @Operation(summary = "List the project's handoff integrations")
    @GetMapping
    public List<HandoffIntegrationSummary> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    @GetMapping("/{integrationId}")
    public HandoffIntegrationSummary get(@PathVariable UUID projectId, @PathVariable UUID integrationId) {
        return service.get(projectId, integrationId);
    }

    @Operation(summary = "Create a handoff integration",
            description = "Validates baseUrl (SSRF policy), encrypts the bearer token, generates the inbound webhook "
                    + "secret and returns it once.")
    @PostMapping
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<IssuedResponse> create(@PathVariable UUID projectId, @RequestBody HandoffIntegrationRequest request,
                                                 Authentication authentication) {
        IssuedHandoffIntegration issued = service.create(projectId, request.toInput(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(IssuedResponse.of(issued));
    }

    @PutMapping("/{integrationId}")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public HandoffIntegrationSummary update(@PathVariable UUID projectId, @PathVariable UUID integrationId,
                                            @RequestBody HandoffIntegrationRequest request, Authentication authentication) {
        return service.update(projectId, integrationId, request.toInput(), AuthenticatedPrincipals.principalId(authentication));
    }

    @Operation(summary = "Rotate the inbound webhook secret", description = "The old secret stops working at once.")
    @PostMapping("/{integrationId}/rotate-secret")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public IssuedResponse rotateSecret(@PathVariable UUID projectId, @PathVariable UUID integrationId,
                                       Authentication authentication) {
        return IssuedResponse.of(service.rotateSecret(projectId, integrationId, AuthenticatedPrincipals.principalId(authentication)));
    }

    @Operation(summary = "Test the integration",
            description = "Calls POST {baseUrl}/conversations with a test body, then /conversations/{id}/end. "
                    + "Always 200; see ok/error.")
    @PostMapping("/{integrationId}/test")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public HandoffIntegrationTester.TestResult test(@PathVariable UUID projectId, @PathVariable UUID integrationId) {
        return tester.test(projectId, integrationId);
    }

    @DeleteMapping("/{integrationId}")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @PathVariable UUID integrationId,
                                       Authentication authentication) {
        service.delete(projectId, integrationId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
