package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.connections.reranker.RerankerModels;
import com.platform.application.connections.reranker.RerankerPayload;
import com.platform.application.connections.reranker.RerankerService;
import com.platform.application.connections.reranker.RerankerService.RerankerView;
import com.platform.application.connections.reranker.RerankerService.TestResponse;
import com.platform.application.connections.vectordb.VectorDatabaseFields;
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
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Rerankers (contract v2 §2). MEMBER reads; ADMIN tests and writes. POST/PUT need a
 * passing {@code testRunId} from {@code POST .../rerankers/test} for the same payload (409
 * {@code test_required} otherwise). {@code GET /api/v1/rerankers/catalog/{provider}/models} is static.
 */
@RestController
public class RerankerController {

    private final RerankerService service;

    public RerankerController(RerankerService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/rerankers/catalog/{provider}/models")
    public List<RerankerModels.ModelCard> models(@PathVariable String provider) {
        return service.models(provider);
    }

    /** Provider fields of the Credentials/Ranking steps (generic wizard), incl. one {@code type: credential} entry. */
    @GetMapping("/api/v1/rerankers/catalog/{provider}/fields")
    public List<VectorDatabaseFields.Field> fields(@PathVariable String provider) {
        return service.fields(provider);
    }

    /** Credentials step: {@code {provider, credentialRef | secretValue, config?, model?}} → {@code {ok, keyHint, message, latencyMs}}. */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/rerankers/verify-credentials")
    public RerankerService.VerifyResult verify(@PathVariable UUID projectId, @RequestBody RerankerPayload payload) {
        return service.verify(projectId, payload);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/rerankers/test")
    public TestResponse test(@PathVariable UUID projectId, @RequestBody RerankerPayload payload) {
        return service.test(projectId, payload);
    }

    @GetMapping("/api/v1/projects/{projectId}/rerankers")
    public List<RerankerView> list(@PathVariable UUID projectId) {
        return service.list(projectId);
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PostMapping("/api/v1/projects/{projectId}/rerankers")
    public ResponseEntity<RerankerView> create(@PathVariable UUID projectId, @RequestBody RerankerPayload payload,
                                               Authentication authentication) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.create(projectId, payload, AuthenticatedPrincipals.principalId(authentication)));
    }

    @GetMapping("/api/v1/rerankers/{rerankerId}")
    public RerankerView get(@PathVariable UUID rerankerId) {
        return service.get(rerankerId).orElseThrow(() -> new NoSuchElementException("Reranker not found"));
    }

    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @PutMapping("/api/v1/rerankers/{rerankerId}")
    public RerankerView update(@PathVariable UUID rerankerId, @RequestBody RerankerPayload payload, Authentication authentication) {
        return service.update(rerankerId, payload, AuthenticatedPrincipals.principalId(authentication));
    }

    /** 409 {@code {errorCode: IN_USE, usedBy}} while a knowledge base or agent KB grant uses it. */
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    @DeleteMapping("/api/v1/rerankers/{rerankerId}")
    public ResponseEntity<Void> delete(@PathVariable UUID rerankerId, Authentication authentication) {
        service.delete(rerankerId, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
