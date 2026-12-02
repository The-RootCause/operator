package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.compat.TranscriptStateService;
import com.platform.application.compat.TranscriptStateService.TranscriptState;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Voiceflow-style state endpoints keyed by <b>transcript</b> (= one conversation, our conversation
 * id) rather than Voiceflow's user id. Authenticated by a runtime API key on the {@code @Order(0)}
 * chain (stateless, no CSRF); the transcript must belong to an environment of the key's project,
 * else 404. Every response is the state object {@code {"transcriptId", "variables": {...},
 * "updatedAt"}}. See {@link TranscriptStateService} for validation, recording and the
 * ended-conversation (409) rule.
 */
@RestController
@Tag(name = "Runtime Transcript State",
        description = "Read/replace/reset/merge a conversation's state.* variables with a runtime API key")
public class RuntimeTranscriptStateController {

    private final TranscriptStateService transcriptStateService;

    public RuntimeTranscriptStateController(TranscriptStateService transcriptStateService) {
        this.transcriptStateService = transcriptStateService;
    }

    /** {@code PUT} body: Voiceflow's state object; only {@code variables} is interpreted (stack/storage ignored). */
    public record ReplaceStateBody(JsonNode variables) {
    }

    @Operation(summary = "Get a transcript's state",
            description = "Returns `{transcriptId, variables, updatedAt}`. Auth: `Authorization: <runtime API key>`.")
    @GetMapping("/state/transcript/{transcriptId}")
    public TranscriptState get(@PathVariable String transcriptId, Authentication authentication) {
        return transcriptStateService.get(principal(authentication).projectId(), transcriptId);
    }

    @Operation(summary = "Replace a transcript's state",
            description = "Body `{\"variables\": {...}}`: the state becomes exactly these variables (other keys "
                    + "are removed; a null value = absent). Same validation as initial state (400 with `field`), "
                    + "409 `CONVERSATION_ENDED` for an ended conversation.")
    @PutMapping("/state/transcript/{transcriptId}")
    public TranscriptState replace(@PathVariable String transcriptId, @RequestBody(required = false) ReplaceStateBody body,
                                   Authentication authentication) {
        RuntimeApiKeyPrincipal principal = principal(authentication);
        return transcriptStateService.replace(principal.projectId(), transcriptId,
                body == null ? null : body.variables(), principal.actor());
    }

    @Operation(summary = "Reset a transcript's state",
            description = "Resets the state to the environment's declared defaults (what a new conversation starts "
                    + "with); undeclared keys and keys without a default are removed. Returns the state object.")
    @DeleteMapping("/state/transcript/{transcriptId}")
    public TranscriptState reset(@PathVariable String transcriptId, Authentication authentication) {
        RuntimeApiKeyPrincipal principal = principal(authentication);
        return transcriptStateService.reset(principal.projectId(), transcriptId, principal.actor());
    }

    @Operation(summary = "Merge a transcript's variables",
            description = "Body is the variables object itself (`{\"tier\": 3, \"plan\": null}`): set/overwrite, "
                    + "`null` removes, other keys untouched.")
    @PatchMapping("/state/transcript/{transcriptId}/variables")
    public TranscriptState patchVariables(@PathVariable String transcriptId, @RequestBody(required = false) JsonNode body,
                                          Authentication authentication) {
        RuntimeApiKeyPrincipal principal = principal(authentication);
        return transcriptStateService.patchVariables(principal.projectId(), transcriptId, body, principal.actor());
    }

    private static RuntimeApiKeyPrincipal principal(Authentication authentication) {
        return (RuntimeApiKeyPrincipal) authentication.getPrincipal();
    }
}
