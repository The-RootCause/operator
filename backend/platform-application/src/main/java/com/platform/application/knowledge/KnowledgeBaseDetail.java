package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Detail read DTO for a single knowledge base: the KB itself plus its sources' ingestion status.
 *
 * <p>{@code sourceBlobSha} exists specifically so a caller can round-trip it back as
 * {@code KnowledgeBaseChangeRequest.baseCommitSha()} on a subsequent {@code PUT .../changes} —
 * despite that field's name, {@code KnowledgeBaseDefinitionWriter.proposeKnowledgeBaseChange} treats it
 * as a git **blob** sha (the file's own content hash) for optimistic-concurrency compare-and-swap,
 * not a commit sha. {@code sourceCommitSha} (the commit that last touched this file) and
 * {@code sourceBlobSha} (that file's own blob hash at that commit) are two different values — found
 * live: without this field, every caller could only supply {@code sourceCommitSha} as
 * {@code baseCommitSha}, which never matches the real blob sha the write path compares against, so
 * {@code PUT .../knowledge-bases/{kbId}/changes} 409'd with {@code STALE_BASE} unconditionally, on
 * the very first edit attempt, for every knowledge base. {@link com.platform.domain.Tool}/{@link
 * com.platform.domain.Agent} already got this right (both expose {@code sourceBlobSha} alongside
 * {@code sourceCommitSha}) — this DTO had simply never been given the same field.
 */
public record KnowledgeBaseDetail(
        UUID id,
        String slug,
        String syncStatus,
        String sourceCommitSha,
        String sourceBlobSha,
        UUID embeddingModelConfigId,
        JsonNode chunkingConfig,
        Instant updatedAt,
        Instant lastRefreshedAt,
        Integer embeddingDimension,
        List<KbSourceView> sources,
        UUID vectorDatabaseId,
        String vectorDatabaseName,
        RetrievalView retrieval,
        boolean needsReindex) {

    /**
     * Effective KB-level retrieval settings (stored values with defaults filled in — see
     * {@code RetrievalSettingsResolver}); {@code rerankerId} null = no reranking; candidates/keepTop/minScore fall back to the reranker's own defaults.
     * {@code mode} ({@code vector}|{@code hybrid}), {@code minRelevance}, {@code llmRerankModelConfigId} and
     * {@code keywordLanguage}, {@code weakHitThreshold} are the docs/retrieval.md settings; {@code hybridSupported} is false when the KB's
     * store isn't Postgres (hybrid then runs vector-only); {@code config} is the stored {@code retrieval}
     * object as saved (no defaults filled in) — what a client merges its edits into before a PUT.
     */
    public record RetrievalView(int topK, double minScore, UUID rerankerId, int rerankCandidates, int rerankKeepTop,
                                Double rerankMinScore, String mode, Double minRelevance, UUID llmRerankModelConfigId,
                                String keywordLanguage, double weakHitThreshold, boolean hybridSupported, JsonNode config) {
    }
}
