package com.platform.application.observability;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An observability destination as the API returns it (docs/integrations-contract.md §6). Header
 * <b>values</b> and secret field values are never included: only which header names are set
 * ({@code headers: [{"name": "Authorization", "set": true}]}) and which secret fields are set
 * ({@code secretFieldsSet}). {@code fields} holds the non-secret field values; {@code environmentIds}
 * empty = every environment.
 */
public record ObservabilityDestinationSummary(
        UUID id,
        UUID projectId,
        String name,
        String preset,
        String endpoint,
        String protocol,
        List<HeaderState> headers,
        boolean enabled,
        boolean captureContent,
        Instant createdAt,
        Instant updatedAt,
        String region,
        Map<String, String> fields,
        List<String> secretFieldsSet,
        List<UUID> environmentIds,
        LastTest lastTest) {

    public record HeaderState(String name, boolean set) {
    }

    /** {@code status}: {@code PASSED} / {@code FAILED}. */
    public record LastTest(String status, Instant at, Integer httpStatus, String message) {
    }
}
