package com.platform.application.function;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire DTOs of the functions API (docs/functions.md "DTOs"). */
public final class FunctionViews {

    private FunctionViews() {
    }

    public record LastRun(UUID id, String status, Instant startedAt) {
    }

    public record FunctionSummary(UUID id, UUID environmentId, String slug, String name, String description,
                                  List<String> triggers, int stepCount, String syncStatus, Instant updatedAt,
                                  LastRun lastRun) {
    }

    public record FunctionDto(UUID id, UUID environmentId, String slug, String name, String description,
                              List<String> triggers, int stepCount, String syncStatus, Instant updatedAt,
                              LastRun lastRun, String filePath, JsonNode definition, String sourceCommitSha,
                              String sourceBlobSha) {
    }

    public record FunctionRunSummary(UUID id, UUID functionId, String functionSlug, UUID conversationId, String trigger,
                                     String status, String error, Instant startedAt, Instant finishedAt, Long durationMs) {
    }

    public record FunctionRunDto(UUID id, UUID functionId, String functionSlug, UUID conversationId, String trigger,
                                 String status, String error, Instant startedAt, Instant finishedAt, Long durationMs,
                                 UUID environmentId, JsonNode params, JsonNode output, JsonNode steps,
                                 String sourceCommitSha, String triggeredBy,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String testRunId) {
    }

    public record ValidationError(String path, String message) {
    }

    public record ValidationResult(boolean valid, List<ValidationError> errors) {
    }
}
