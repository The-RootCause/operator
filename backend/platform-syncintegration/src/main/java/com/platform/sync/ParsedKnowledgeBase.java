package com.platform.sync;

import java.util.List;
import java.util.Map;

/**
 * Parsed shape of a {@code knowledge/<slug>/kb.yaml} file.
 *
 * @param id                     stable identity, independent of filename/slug
 * @param filePath               path this was parsed from
 * @param blobSha                blob sha this was parsed from
 * @param slug                   current filename-derived slug
 * @param embeddingModelConfigRef reference to the embedding model config (by slug, or legacy id)
 * @param chunkingConfig         chunking parameters, as a plain nested-map tree
 * @param sourceUris             legacy {@code sources:} strings ({@code <TYPE>:<uri>}); derived from
 *                               {@code sources} when those are set
 * @param vectorDatabaseRef      {@code vector_database:} — slug of the project's vector database connection;
 *                               null/absent = the built-in pgvector store
 * @param retrievalConfig        {@code retrieval:} — {@code top_k, min_score, reranker (slug),
 *                               rerank_top_n, rerank_min_score}; empty/absent = defaults
 * @param sources                the structured {@code sources:} list ({@link ParsedKbSource});
 *                               {@code null} = undeclared (absent, or the legacy string form) — a sync
 *                               then leaves the stored sources alone
 */
public record ParsedKnowledgeBase(
        String id,
        String filePath,
        String blobSha,
        String slug,
        String embeddingModelConfigRef,
        Map<String, Object> chunkingConfig,
        List<String> sourceUris,
        String vectorDatabaseRef,
        Map<String, Object> retrievalConfig,
        List<ParsedKbSource> sources
) implements ParsedEntity {

    public ParsedKnowledgeBase {
        if (sources != null) {
            sources = List.copyOf(sources);
            sourceUris = sources.stream().map(s -> ParsedKbSource.sourceTypeOf(s.type()) + ":" + s.ref()).toList();
        } else if (sourceUris == null) {
            sourceUris = List.of();
        }
    }
}
