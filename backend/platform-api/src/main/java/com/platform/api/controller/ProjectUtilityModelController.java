package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.modelconfig.UtilityChatModelService;
import com.platform.application.modelconfig.UtilityChatModelService.UtilityModelView;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The project's <b>utility model</b>: the chat model platform helper calls use (transcript
 * translation, contextual query rewrite). {@code GET} (MEMBER) →
 * {@code {configuredModelConfigId, effectiveModelConfigId, effectiveModelName, automatic}};
 * {@code PUT} (ADMIN) body {@code {"modelConfigId": "<uuid>" | null}} — null = automatic (the
 * cheapest non-reasoning chat model). 400 {@code field: modelConfigId} when it isn't a chat model of
 * the project. See docs/transcript-translation.md "Utility model".
 */
@RestController
public class ProjectUtilityModelController {

    public record UtilityModelRequest(UUID modelConfigId) {
    }

    private final UtilityChatModelService utilityChatModels;

    public ProjectUtilityModelController(UtilityChatModelService utilityChatModels) {
        this.utilityChatModels = utilityChatModels;
    }

    @GetMapping("/api/v1/projects/{projectId}/utility-model")
    public UtilityModelView get(@PathVariable UUID projectId) {
        return utilityChatModels.view(projectId);
    }

    @PutMapping("/api/v1/projects/{projectId}/utility-model")
    @PreAuthorize("@orgAccess.atLeast('ADMIN')")
    public UtilityModelView put(@PathVariable UUID projectId, @RequestBody(required = false) UtilityModelRequest request,
                                Authentication authentication) {
        return utilityChatModels.set(projectId, request == null ? null : request.modelConfigId(),
                AuthenticatedPrincipals.principalId(authentication));
    }
}
