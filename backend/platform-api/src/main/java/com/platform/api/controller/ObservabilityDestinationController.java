package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.observability.ObservabilityDestinationService;
import com.platform.application.observability.ObservabilityDestinationService.DestinationInput;
import com.platform.application.observability.ObservabilityDestinationSummary;
import com.platform.application.observability.ObservabilityDestinationTester;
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
import java.util.Map;
import java.util.UUID;

/**
 * Per-project OTLP trace destinations (OpenInference spans of this project's chat turns). MEMBER
 * reads; ADMIN creates, updates, deletes and sends test spans. Header values are write-only: the
 * summary lists header names with {@code set: true}. See {@code backend/CLAUDE.md} "Observability".
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/observability-destinations")
@Tag(name = "Observability", description = "Per-project OTLP trace destinations")
public class ObservabilityDestinationController {

    private final ObservabilityDestinationService service;
    private final ObservabilityDestinationTester tester;

    public ObservabilityDestinationController(ObservabilityDestinationService service, ObservabilityDestinationTester tester) {
        this.service = service;
        this.tester = tester;
    }

    /**
     * Create/update/draft-test body (docs/integrations-contract.md §6). On update {@code null} fields
     * keep the stored value. {@code fields}: the preset's credential fields (an absent/empty secret
     * keeps the stored one). {@code headers}: the V9_1 raw patch ({@code null} keeps every header; a
     * non-empty value sets/replaces, {@code ""}/{@code null} removes). A blank {@code endpoint} = the
     * region's, else the preset's. {@code destinationId} is only read by the draft test.
     */
    public record DestinationRequest(String name, String preset, String endpoint, String protocol, String region,
                                     Map<String, String> fields, Map<String, String> headers, Boolean enabled,
                                     Boolean captureContent, List<UUID> environmentIds, String testRunId,
                                     UUID destinationId) {
        DestinationInput toInput() {
            return new DestinationInput(name, preset, endpoint, protocol, region, fields, headers, enabled, captureContent,
                    environmentIds, testRunId);
        }
    }

    @Operation(summary = "List the project's observability destinations")
    @GetMapping
    public List<ObservabilityDestinationSummary> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    @GetMapping("/{destinationId}")
    public ObservabilityDestinationSummary get(@PathVariable UUID projectId, @PathVariable UUID destinationId) {
        return service.get(projectId, destinationId);
    }

    @Operation(summary = "Create an observability destination",
            description = "Validates the preset, protocol and endpoint (SSRF policy) and encrypts header values.")
    @PostMapping
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<ObservabilityDestinationSummary> create(@PathVariable UUID projectId,
                                                                  @RequestBody DestinationRequest request,
                                                                  Authentication authentication) {
        ObservabilityDestinationSummary created = service.create(projectId, request.toInput(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{destinationId}")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ObservabilityDestinationSummary update(@PathVariable UUID projectId, @PathVariable UUID destinationId,
                                                  @RequestBody DestinationRequest request, Authentication authentication) {
        return service.update(projectId, destinationId, request.toInput(), AuthenticatedPrincipals.principalId(authentication));
    }

    @DeleteMapping("/{destinationId}")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @PathVariable UUID destinationId,
                                       Authentication authentication) {
        service.delete(projectId, destinationId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Test an unsaved destination",
            description = "Validates the body like a save (400 {field, message}), sends one test span and returns a testRunId "
                    + "that a create/update can present. With destinationId, stored secrets/headers fill what the body omits. "
                    + "Otherwise always 200; see ok/details.kind.")
    @PostMapping("/test")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ObservabilityDestinationTester.TestResponse testDraft(@PathVariable UUID projectId, @RequestBody DestinationRequest request) {
        return tester.testDraft(projectId, request.destinationId(), request.toInput());
    }

    @Operation(summary = "Send a test span",
            description = "Exports one test span to the saved destination (enabled or not) and records lastTest. Always 200; "
                    + "see ok/details.kind. testRunId is null.")
    @PostMapping("/{destinationId}/test")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ObservabilityDestinationTester.TestResponse test(@PathVariable UUID projectId, @PathVariable UUID destinationId,
                                                         Authentication authentication) {
        return tester.test(projectId, destinationId, AuthenticatedPrincipals.principalId(authentication));
    }
}
