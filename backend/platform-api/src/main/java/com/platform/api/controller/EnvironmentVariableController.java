package com.platform.api.controller;

import com.platform.api.web.NotFound;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.environment.EnvironmentVariableService;
import com.platform.application.environment.EnvironmentVariableSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
 * CRUD over an environment's {@code environment_variables} — the human-managed "common variables"
 * a tool's {@code {{vars.*}}} template namespace resolves against. Mirrors {@link
 * ModelConfigController}'s shape for an environment-scoped, plain (non-git-synced) resource; see
 * {@link EnvironmentVariableService}'s javadoc for the masking + update-semantics discipline
 * (a secret row's real value is never returned once stored, and a {@code null} {@code value} on
 * update means "leave it unchanged").
 */
@RestController
public class EnvironmentVariableController {

    private final EnvironmentVariableService environmentVariableService;

    public EnvironmentVariableController(EnvironmentVariableService environmentVariableService) {
        this.environmentVariableService = environmentVariableService;
    }

    @GetMapping("/api/v1/environments/{envId}/variables")
    public List<EnvironmentVariableSummary> list(@PathVariable UUID envId) {
        return environmentVariableService.listByEnvironment(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/variables/{id}")
    public ResponseEntity<EnvironmentVariableSummary> get(@PathVariable UUID envId, @PathVariable UUID id) {
        return environmentVariableService.get(envId, id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("Environment variable", id));
    }

    /** {@code value} is required on create; {@code isSecret} defaults to {@code false} when
     * omitted (Jackson leaves a missing {@code boolean} field at its default). */
    /**
     * {@code type} (string, number, boolean, json) and {@code description} are the variable's schema
     * in {@code variables.yaml}, next to {@code key} and {@code isSecret}; {@code value} stays in
     * Postgres. On update, omitted type/description keep the current ones.
     */
    public record EnvironmentVariableRequest(String key, String value, boolean isSecret, String type, String description) {
    }

    @PostMapping("/api/v1/environments/{envId}/variables")
    public ResponseEntity<EnvironmentVariableSummary> create(
            @PathVariable UUID envId, @RequestBody EnvironmentVariableRequest request, Authentication authentication) {
        EnvironmentVariableSummary created = environmentVariableService.create(
                envId, request.key(), request.value(), request.isSecret(), request.type(), request.description(),
                AuthenticatedPrincipals.principalId(authentication));
        // 202: proposed as a pull request (protected environment), not created yet.
        return ResponseEntity.status(created.pendingPrUrl() != null ? HttpStatus.ACCEPTED : HttpStatus.CREATED).body(created);
    }

    /** A {@code null} {@code value} means "keep the currently stored value" — see class javadoc. */
    @PutMapping("/api/v1/environments/{envId}/variables/{id}")
    public ResponseEntity<EnvironmentVariableSummary> update(
            @PathVariable UUID envId, @PathVariable UUID id, @RequestBody EnvironmentVariableRequest request,
            Authentication authentication) {
        return environmentVariableService.update(
                        envId, id, request.key(), request.value(), request.isSecret(), request.type(), request.description(),
                        AuthenticatedPrincipals.principalId(authentication))
                .map(summary -> ResponseEntity.status(summary.pendingPrUrl() != null ? HttpStatus.ACCEPTED : HttpStatus.OK).body(summary))
                .orElseThrow(() -> NotFound.of("Environment variable", id));
    }

    @DeleteMapping("/api/v1/environments/{envId}/variables/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID envId, @PathVariable UUID id, Authentication authentication) {
        String pendingPrUrl = environmentVariableService.delete(envId, id, AuthenticatedPrincipals.principalId(authentication));
        // 202: the removal was proposed as a pull request (protected environment).
        return pendingPrUrl != null ? ResponseEntity.accepted().build() : ResponseEntity.noContent().build();
    }
}
