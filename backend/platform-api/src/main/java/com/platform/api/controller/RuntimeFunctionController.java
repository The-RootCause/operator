package com.platform.api.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.function.FunctionService;
import com.platform.application.function.FunctionViews;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runtime API: run a function on a transcript with a runtime API key (same {@code @Order(0)} chain
 * and scoping as {@link RuntimeTranscriptStateController}: the transcript must belong to an
 * environment of the key's project, the function is looked up by slug in that environment; else 404).
 */
@RestController
@Tag(name = "Runtime Functions", description = "Run a function on a transcript with a runtime API key")
public class RuntimeFunctionController {

    private final FunctionService functionService;

    public RuntimeFunctionController(FunctionService functionService) {
        this.functionService = functionService;
    }

    public record RuntimeFunctionRunRequest(JsonNode params, @JsonProperty("wait") Boolean waitForResult) {
    }

    @Operation(summary = "Run a function on a transcript",
            description = "Body `{params?, wait? = true}` → the run (`wait` blocks up to 60 s, else RUNNING). "
                    + "Auth: `Authorization: <runtime API key>`.")
    @PostMapping("/state/transcript/{transcriptId}/functions/{slug}/run")
    public FunctionViews.FunctionRunDto run(@PathVariable String transcriptId, @PathVariable String slug,
                                            @RequestBody(required = false) RuntimeFunctionRunRequest body,
                                            Authentication authentication) {
        RuntimeApiKeyPrincipal principal = (RuntimeApiKeyPrincipal) authentication.getPrincipal();
        return functionService.runForTranscript(principal.projectId(), principal.keyPrefix(), transcriptId, slug,
                body == null ? null : body.params(), body == null || body.waitForResult() == null || body.waitForResult());
    }
}
