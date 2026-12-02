package com.platform.api.controller;

import com.platform.api.web.NotFound;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.environment.StateVariableService;
import com.platform.application.environment.StateVariableSummary;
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
 * CRUD over an environment's {@code state_variable_declarations} — the declarative registry for
 * the {@code {{state.*}}} template namespace (what state keys an environment expects, their type,
 * description, and an optional default value). Mirrors {@link EnvironmentVariableController}'s
 * shape exactly for the sibling {@code vars} namespace; see {@link StateVariableService}'s
 * javadoc for how this differs from the runtime {@code conversation_state} store.
 */
@RestController
public class StateVariableController {

    private final StateVariableService stateVariableService;

    public StateVariableController(StateVariableService stateVariableService) {
        this.stateVariableService = stateVariableService;
    }

    @GetMapping("/api/v1/environments/{envId}/state-variables")
    public List<StateVariableSummary> list(@PathVariable UUID envId) {
        return stateVariableService.listByEnvironment(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/state-variables/{id}")
    public ResponseEntity<StateVariableSummary> get(@PathVariable UUID envId, @PathVariable UUID id) {
        return stateVariableService.get(envId, id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> NotFound.of("State variable", id));
    }

    /** {@code type} must be one of {@code STRING}/{@code NUMBER}/{@code BOOLEAN}/{@code OBJECT}.
     * {@code description}/{@code defaultValue} are optional. */
    public record StateVariableRequest(String key, String type, String description, JsonNode defaultValue) {
    }

    @PostMapping("/api/v1/environments/{envId}/state-variables")
    public ResponseEntity<StateVariableSummary> create(
            @PathVariable UUID envId, @RequestBody StateVariableRequest request, Authentication authentication) {
        StateVariableSummary created = stateVariableService.create(
                envId, request.key(), request.type(), request.description(), request.defaultValue(),
                AuthenticatedPrincipals.principalId(authentication));
        // 202: proposed as a pull request (protected environment), not created yet.
        return ResponseEntity.status(created.pendingPrUrl() != null ? HttpStatus.ACCEPTED : HttpStatus.CREATED).body(created);
    }

    @PutMapping("/api/v1/environments/{envId}/state-variables/{id}")
    public ResponseEntity<StateVariableSummary> update(
            @PathVariable UUID envId, @PathVariable UUID id, @RequestBody StateVariableRequest request,
            Authentication authentication) {
        return stateVariableService.update(
                        envId, id, request.key(), request.type(), request.description(), request.defaultValue(),
                        AuthenticatedPrincipals.principalId(authentication))
                .map(summary -> ResponseEntity.status(summary.pendingPrUrl() != null ? HttpStatus.ACCEPTED : HttpStatus.OK).body(summary))
                .orElseThrow(() -> NotFound.of("State variable", id));
    }

    @DeleteMapping("/api/v1/environments/{envId}/state-variables/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID envId, @PathVariable UUID id, Authentication authentication) {
        String pendingPrUrl = stateVariableService.delete(envId, id, AuthenticatedPrincipals.principalId(authentication));
        return pendingPrUrl != null ? ResponseEntity.accepted().build() : ResponseEntity.noContent().build();
    }
}
