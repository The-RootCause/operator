package com.platform.application.observability;

import java.util.List;

/**
 * {@code ObservabilityPreset} as the API returns it ({@code GET /api/v1/observability/presets}):
 * the V9_1 fields plus the wizard's {@code tagline}, {@code regions} (first = default),
 * {@code fields} and {@code freeHeaders} (docs/integrations-contract.md §6).
 */
public record ObservabilityPresetView(
        String id,
        String label,
        String tagline,
        String defaultEndpoint,
        String defaultProtocol,
        List<String> supportedProtocols,
        List<HeaderHint> headers,
        String docsUrl,
        List<RegionView> regions,
        List<FieldView> fields,
        boolean freeHeaders) {

    public record HeaderHint(String name, String placeholder, boolean required) {
    }

    public record RegionView(String id, String label, String endpoint) {
    }

    public record OptionView(String value, String label) {
    }

    /** {@code kind}: {@code secret} | {@code text} | {@code select}; {@code options} only for select. */
    public record FieldView(String key, String label, String kind, boolean required, String placeholder, String help,
                            List<OptionView> options, String defaultValue) {
    }
}
