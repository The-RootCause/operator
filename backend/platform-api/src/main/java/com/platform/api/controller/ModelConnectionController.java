package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.modelconnection.ModelConnectionDraftTester;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionView;
import com.platform.application.modelconnection.ModelConnectionDtos.CredentialsRequest;
import com.platform.application.modelconnection.ModelConnectionDtos.DeleteImpact;
import com.platform.application.modelconnection.ModelConnectionDtos.DiscoverResult;
import com.platform.application.modelconnection.ModelConnectionDtos.DraftTestRequest;
import com.platform.application.modelconnection.ModelConnectionDtos.DraftTestResult;
import com.platform.application.modelconnection.ModelConnectionDtos.FieldSpec;
import com.platform.application.modelconnection.ModelConnectionDtos.VerifyResult;
import com.platform.application.modelconnection.ModelConnectionService;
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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Language-model connections (docs/integrations-contract.md v2 §1).
 *
 * <p>Auth: project {@code MEMBER} reads; {@code ADMIN} verifies, discovers, tests and writes.
 * Membership (404 otherwise) comes from {@code OrgAccessInterceptor} through the {@code projectId}
 * / {@code modelConnectionId} path variables. Verify, discover and test are ADMIN-only because
 * they resolve, and send out, the project's secrets.
 *
 * <p>Saves require a passing draft {@code testRunId} for the same payload from the last 15 minutes
 * (409 {@code test_required}). Removing a model or deleting a connection that's still in use is a
 * 409 {@code IN_USE}.
 */
@RestController
public class ModelConnectionController {

    private final ModelConnectionService service;
    private final ModelConnectionDraftTester tester;

    public ModelConnectionController(ModelConnectionService service, ModelConnectionDraftTester tester) {
        this.service = service;
        this.tester = tester;
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/model-connections/verify-credentials")
    public VerifyResult verify(@PathVariable UUID projectId, @RequestBody CredentialsRequest request) {
        return service.verify(projectId, request);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/model-connections/discover")
    public DiscoverResult discover(@PathVariable UUID projectId, @RequestBody CredentialsRequest request) {
        return service.discover(projectId, request);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/model-connections/test")
    public DraftTestResult test(@PathVariable UUID projectId, @RequestBody DraftTestRequest request) {
        return tester.run(projectId, request);
    }

    /** Wizard fields per provider; static, so any authenticated user may read it (like the catalog). */
    @GetMapping("/api/v1/model-connections/catalog/{provider}/fields")
    public List<FieldSpec> fields(@PathVariable String provider) {
        return service.fields(provider);
    }

    @GetMapping("/api/v1/projects/{projectId}/model-connections")
    public List<ConnectionView> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/model-connections")
    public ResponseEntity<ConnectionView> create(@PathVariable UUID projectId, @RequestBody ConnectionPayload payload,
                                                 Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.create(projectId, payload, AuthenticatedPrincipals.principalId(authentication)));
    }

    @GetMapping("/api/v1/model-connections/{modelConnectionId}")
    public ConnectionView get(@PathVariable UUID modelConnectionId) {
        return service.get(modelConnectionId);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/model-connections/{modelConnectionId}")
    public ConnectionView update(@PathVariable UUID modelConnectionId, @RequestBody ConnectionPayload payload,
                                 Authentication authentication) {
        return service.update(modelConnectionId, payload, AuthenticatedPrincipals.principalId(authentication));
    }

    /**
     * What deleting this connection does to the project defaults: per vacated role, the healthy
     * (last test passed), kind-matching model that takes it over, or null ids when it's left unset.
     */
    @GetMapping("/api/v1/model-connections/{modelConnectionId}/delete-impact")
    public DeleteImpact deleteImpact(@PathVariable UUID modelConnectionId) {
        return service.deleteImpact(modelConnectionId);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/model-connections/{modelConnectionId}")
    public ResponseEntity<Void> delete(@PathVariable UUID modelConnectionId, Authentication authentication) {
        service.delete(modelConnectionId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
