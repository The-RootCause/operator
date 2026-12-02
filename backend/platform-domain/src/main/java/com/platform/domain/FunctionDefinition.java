package com.platform.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A function (docs/functions.md): a small, deterministic step pipeline materialized from the
 * git-tracked {@code functions/<slug>/function.yaml} file. {@code definition} is the YAML document
 * as JSON (minus the stable {@code id}); {@code triggerTypes} are its {@code triggers[].on} values.
 */
public record FunctionDefinition(
        UUID id,
        UUID environmentId,
        String slug,
        String filePath,
        String name,
        String description,
        JsonNode definition,
        List<String> triggerTypes,
        String sourceCommitSha,
        String sourceBlobSha,
        SyncStatus syncStatus,
        Instant updatedAt,
        /* URL of the open pull request proposing a change to this function; null when none. */
        String pendingPrUrl
) {
}
