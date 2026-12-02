package com.platform.api.controller;

import com.platform.application.definition.DefinitionTypeRegistry;
import com.platform.application.definition.DefinitionTypeView;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The registered git-tracked definition types ({@code DefinitionTypeRegistry}): key, snapshot type,
 * repository layout and a path pattern, so clients map a changed file to its type without a
 * hard-coded table (the merge view's changed-resource list).
 */
@RestController
public class DefinitionTypeController {

    private final DefinitionTypeRegistry definitionTypes;

    public DefinitionTypeController(DefinitionTypeRegistry definitionTypes) {
        this.definitionTypes = definitionTypes;
    }

    @Operation(summary = "List the git-tracked definition types",
            description = "Every type in sync/merge order (referenced types first, agents last).")
    @GetMapping("/api/v1/definition-types")
    public List<DefinitionTypeView> list() {
        return definitionTypes.views();
    }
}
