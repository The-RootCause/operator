package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.connections.vectordb.VectorDatabaseFields;
import com.platform.application.connections.vectordb.VectorDatabasePayload;
import com.platform.application.connections.vectordb.VectorDatabaseService;
import com.platform.application.connections.vectordb.VectorDatabaseService.EnvironmentColumn;
import com.platform.application.connections.vectordb.VectorDatabaseService.TestResponse;
import com.platform.application.connections.vectordb.VectorDatabaseService.VectorDatabaseView;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Vector databases (contract v2 §3). MEMBER reads; ADMIN tests and writes.
 * POST/PUT need a passing {@code testRunId} from {@code POST .../vector-databases/test} for the same
 * payload (else 409 {@code test_required}); environments listed in {@code skippedEnvironments} may
 * have failed.
 */
@RestController
public class VectorDatabaseController {

    private final VectorDatabaseService service;

    public VectorDatabaseController(VectorDatabaseService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/projects/{projectId}/vector-databases/catalog/{provider}/fields")
    public List<VectorDatabaseFields.Field> fields(@PathVariable UUID projectId, @PathVariable String provider) {
        return service.fields(provider);
    }

    /**
     * Per-environment collection names exactly as the test/save/runtime will use them (naming plus the
     * provider's normalization), for the wizard's preview.
     */
    @GetMapping("/api/v1/projects/{projectId}/vector-databases/catalog/{provider}/collection-names")
    public List<EnvironmentColumn> collectionNames(@PathVariable UUID projectId, @PathVariable String provider,
                                                   @RequestParam String collection,
                                                   @RequestParam(defaultValue = "true") boolean separatePerEnvironment) {
        return service.collectionNames(projectId, provider, collection, separatePerEnvironment);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/vector-databases/test")
    public TestResponse test(@PathVariable UUID projectId, @RequestBody VectorDatabasePayload payload) {
        return service.test(projectId, payload);
    }

    @GetMapping("/api/v1/projects/{projectId}/vector-databases")
    public List<VectorDatabaseView> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/vector-databases")
    public ResponseEntity<VectorDatabaseView> create(@PathVariable UUID projectId, @RequestBody VectorDatabasePayload payload,
                                                     Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.create(projectId, payload, AuthenticatedPrincipals.principalId(authentication)));
    }

    @GetMapping("/api/v1/vector-databases/{vectorDatabaseId}")
    public VectorDatabaseView get(@PathVariable UUID vectorDatabaseId) {
        return service.get(vectorDatabaseId).orElseThrow(() -> new NoSuchElementException("Vector database not found"));
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/vector-databases/{vectorDatabaseId}")
    public VectorDatabaseView update(@PathVariable UUID vectorDatabaseId, @RequestBody VectorDatabasePayload payload,
                                     Authentication authentication) {
        return service.update(vectorDatabaseId, payload, AuthenticatedPrincipals.principalId(authentication));
    }

    /** 409 {@code {errorCode: IN_USE, usedBy}} while a knowledge base uses it. */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/vector-databases/{vectorDatabaseId}")
    public ResponseEntity<Void> delete(@PathVariable UUID vectorDatabaseId, Authentication authentication) {
        service.delete(vectorDatabaseId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
