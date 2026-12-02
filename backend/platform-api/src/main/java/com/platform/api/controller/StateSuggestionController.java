package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.state.StateShapeObservationService;
import com.platform.application.state.StateShapeSuggestion;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Schema detection: suggested {@code state.*} declarations from repeated initialization shapes
 * ({@link StateShapeObservationService}). Membership via {@code {envId}} (MEMBER+ reads); declare and
 * dismiss are ADMIN.
 */
@RestController
public class StateSuggestionController {

    private final StateShapeObservationService observations;

    public StateSuggestionController(StateShapeObservationService observations) {
        this.observations = observations;
    }

    /** Optional body of {@code declare}: overrides for the inferred type / generated description / no default. */
    public record DeclareRequest(String type, String description, JsonNode defaultValue) {
    }

    @GetMapping("/api/v1/environments/{envId}/state-variables/suggestions")
    public List<StateShapeSuggestion> list(@PathVariable UUID envId) {
        return observations.suggestions(envId);
    }

    @PostMapping("/api/v1/environments/{envId}/state-variables/suggestions/{key}/declare")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<StateVariableSummary> declare(
            @PathVariable UUID envId, @PathVariable String key, @RequestBody(required = false) DeclareRequest request,
            Authentication authentication) {
        StateVariableSummary created = observations.declare(envId, key,
                request == null ? null : request.type(),
                request == null ? null : request.description(),
                request == null ? null : request.defaultValue(),
                AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PostMapping("/api/v1/environments/{envId}/state-variables/suggestions/{key}/dismiss")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public ResponseEntity<Void> dismiss(@PathVariable UUID envId, @PathVariable String key, Authentication authentication) {
        observations.dismiss(envId, key, AuthenticatedPrincipals.principalId(authentication));
        return ResponseEntity.noContent().build();
    }
}
