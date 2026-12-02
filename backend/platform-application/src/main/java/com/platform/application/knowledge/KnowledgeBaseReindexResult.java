package com.platform.application.knowledge;

import java.time.Instant;
import java.util.List;

/**
 * Real (synchronous) outcome of a {@link KnowledgeIngestionService#reindex} pass — as opposed to
 * the old simulated {@code {"status":"queued"}} body, this reports what actually happened per
 * source. {@code status} is {@code "completed"} (ran, even if some/all sources failed —
 * {@code sourcesFailed} and {@code errors} carry the detail) or {@code "skipped"} (KB has no
 * sources, or no embedding model configured at all — nothing to do).
 */
public record KnowledgeBaseReindexResult(
        String status,
        int sourcesProcessed,
        int sourcesFailed,
        Instant lastRefreshedAt,
        List<String> errors) {
}
