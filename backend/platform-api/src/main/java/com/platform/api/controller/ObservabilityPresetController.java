package com.platform.api.controller;

import com.platform.application.observability.ObservabilityDestinationService;
import com.platform.application.observability.ObservabilityPresetView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Known OTLP destination presets (default endpoint/protocol and expected headers). Any authenticated user. */
@RestController
@Tag(name = "Observability", description = "Per-project OTLP trace destinations")
public class ObservabilityPresetController {

    private final ObservabilityDestinationService service;

    public ObservabilityPresetController(ObservabilityDestinationService service) {
        this.service = service;
    }

    @Operation(summary = "List observability destination presets")
    @GetMapping("/api/v1/observability/presets")
    public List<ObservabilityPresetView> presets() {
        return service.presets();
    }
}
