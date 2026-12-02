package com.platform.domain.integration;

import java.util.UUID;

/**
 * Effective retrieval settings for one KB in one context (agent turn, test query), after resolving
 * agent grant override → KB {@code retrieval} → re-ranker connection defaults → platform defaults.
 *
 * @param topK                   results when NOT re-ranking
 * @param minScore               vector-similarity cut-off of the store query
 * @param rerankerId             re-ranker connection, {@code null} = no connection re-ranking
 * @param rerankCandidates       candidates fetched for the re-ranker
 * @param rerankKeepTop          results kept after re-ranking
 * @param rerankMinScore         optional re-rank score cut-off
 * @param mode                   {@link #MODE_VECTOR} (default) or {@link #MODE_HYBRID} (Postgres full-text
 *                               + vector, fused with Reciprocal Rank Fusion; vector-only on stores
 *                               that aren't Postgres)
 * @param minRelevance           optional floor on the normalised pre-fusion relevance (0..1) of each
 *                               retriever's hits; {@code null} = no floor
 * @param llmRerankModelConfigId chat model config used as an LLM listwise re-ranker, {@code null} = none
 * @param keywordLanguage        Postgres text-search configuration for hybrid mode ({@code simple} by default)
 * @param weakHitThreshold       a retrieval whose best normalised relevance is below this is a weak hit
 *                               ({@value #DEFAULT_WEAK_HIT_THRESHOLD} by default)
 */
public record RetrievalSettings(int topK, double minScore, UUID rerankerId, int rerankCandidates, int rerankKeepTop,
                                Double rerankMinScore, String mode, Double minRelevance, UUID llmRerankModelConfigId,
                                String keywordLanguage, double weakHitThreshold) {

    public static final int DEFAULT_TOP_K = 5;
    /** The pre-existing KnowledgeRetrieverFactoryImpl default. */
    public static final double DEFAULT_MIN_SCORE = 0.6;
    public static final int DEFAULT_RERANK_CANDIDATES = 50;
    /** An LLM listwise re-ranker reads every candidate in one prompt, so it gets a smaller default pool. */
    public static final int DEFAULT_LLM_RERANK_CANDIDATES = 20;
    public static final int DEFAULT_RERANK_KEEP_TOP = 5;
    public static final String MODE_VECTOR = "vector";
    public static final String MODE_HYBRID = "hybrid";
    public static final String DEFAULT_KEYWORD_LANGUAGE = "simple";
    public static final double DEFAULT_WEAK_HIT_THRESHOLD = 0.5;

    public RetrievalSettings {
        mode = MODE_HYBRID.equalsIgnoreCase(mode) ? MODE_HYBRID : MODE_VECTOR;
        keywordLanguage = keywordLanguage == null || keywordLanguage.isBlank() ? DEFAULT_KEYWORD_LANGUAGE : keywordLanguage;
        weakHitThreshold = Double.isNaN(weakHitThreshold) || weakHitThreshold < 0 || weakHitThreshold > 1
                ? DEFAULT_WEAK_HIT_THRESHOLD : weakHitThreshold;
    }

    public static RetrievalSettings defaults() {
        return new RetrievalSettings(DEFAULT_TOP_K, DEFAULT_MIN_SCORE, null, DEFAULT_RERANK_CANDIDATES, DEFAULT_RERANK_KEEP_TOP, null,
                MODE_VECTOR, null, null, null, DEFAULT_WEAK_HIT_THRESHOLD);
    }

    /** True when any re-ranking applies: a re-ranker connection or an LLM listwise re-ranker. */
    public boolean reranks() {
        return rerankerId != null || llmRerankModelConfigId != null;
    }

    public boolean hybrid() {
        return MODE_HYBRID.equals(mode);
    }

    /** Candidates fetched from the store: {@code rerankCandidates} when re-ranking, else {@code topK}. */
    public int fetchCount() {
        return reranks() ? Math.max(rerankCandidates, 1) : Math.max(topK, 1);
    }
}
