package com.platform.langchain4j.retrieval;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Normalised relevance for retrieved chunks (contract: docs/retrieval.md).
 *
 * <p>Every retriever's raw score is mapped to {@code 0..1} <b>before</b> fusion, per retriever, so a
 * single {@code minRelevance} floor means the same thing for vector and keyword hits:
 * <ul>
 *   <li><b>vector</b>: LangChain4j stores report cosine relevance as {@code (1 + cos) / 2}, so an
 *       unrelated chunk still scores ~0.5. The normalised value is the cosine itself,
 *       {@code clamp(2 * score - 1)}: orthogonal or opposite = 0.</li>
 *   <li><b>keyword</b> (Postgres full text): {@code ts_rank_cd(..., 32)} already returns
 *       {@code rank / (rank + 1)}; the value is just clamped.</li>
 *   <li><b>re-ranker</b>: scores already in {@code 0..1} are kept; anything outside (cross-encoder
 *       logits) goes through a sigmoid.</li>
 * </ul>
 * The values travel on the chunk's {@link TextSegment} metadata under the {@code retrieval_*} keys
 * below (LangChain4j's {@link ContentMetadata} is a closed enum). The default content injector
 * only injects metadata keys it is told to, so the model never sees them.
 */
public final class RetrievalRelevance {

    /** Normalised pre-fusion relevance (max over the retrievers that found the chunk). */
    public static final String RELEVANCE = "retrieval_relevance";
    /** {@code vector}, {@code keyword} or {@code vector+keyword}. */
    public static final String SOURCE = "retrieval_source";
    /** Raw keyword rank (normalised {@code ts_rank_cd}), keyword hits only. */
    public static final String KEYWORD_SCORE = "retrieval_keyword_score";
    /** Reciprocal Rank Fusion score, hybrid mode only. */
    public static final String RRF_SCORE = "retrieval_rrf_score";
    /** Normalised re-ranker relevance, re-ranked chunks only. */
    public static final String RERANK_RELEVANCE = "retrieval_rerank_relevance";
    /** The weak-hit threshold of the KB that returned the chunk (stamped by {@code RetrievalStatsRetriever}). */
    public static final String WEAK_HIT_THRESHOLD_KEY = "retrieval_weak_hit_threshold";

    /** Every key this class writes; stripped from the public {@code metadata} of a source. */
    public static final List<String> KEYS = List.of(RELEVANCE, SOURCE, KEYWORD_SCORE, RRF_SCORE, RERANK_RELEVANCE,
            WEAK_HIT_THRESHOLD_KEY);

    /**
     * Default weak-hit threshold: a retrieval whose best final relevance is below it (or that returned
     * nothing) is a weak hit. Configurable per KB / agent grant as {@code retrieval.weakHitThreshold}.
     */
    public static final double WEAK_HIT_THRESHOLD = 0.5;

    public static final String SOURCE_VECTOR = "vector";
    public static final String SOURCE_KEYWORD = "keyword";

    private RetrievalRelevance() {
    }

    public static double vector(double storeScore) {
        return clamp(2 * storeScore - 1);
    }

    public static double keyword(double normalisedRank) {
        return clamp(normalisedRank);
    }

    public static double rerank(double score) {
        if (Double.isNaN(score)) {
            return 0;
        }
        if (score >= 0 && score <= 1) {
            return score;
        }
        return 1 / (1 + Math.exp(-score));
    }

    static double clamp(double v) {
        if (Double.isNaN(v)) {
            return 0;
        }
        return Math.max(0, Math.min(1, v));
    }

    /** Copy of {@code content} with {@code values} added to its segment metadata (content metadata kept). */
    public static Content withSegmentMetadata(Content content, Map<String, Object> values) {
        TextSegment segment = content.textSegment();
        if (segment == null) {
            return content;
        }
        Metadata metadata = segment.metadata() == null ? new Metadata() : segment.metadata().copy();
        values.forEach((k, v) -> {
            if (v instanceof Double d) {
                metadata.put(k, d);
            } else if (v != null) {
                metadata.put(k, String.valueOf(v));
            }
        });
        Map<ContentMetadata, Object> contentMetadata = content.metadata() == null ? Map.of() : new HashMap<>(content.metadata());
        return Content.from(TextSegment.from(segment.text(), metadata), contentMetadata);
    }

    /** The normalised pre-fusion relevance on {@code content}, or null. */
    public static Double relevance(Content content) {
        return segmentDouble(content, RELEVANCE);
    }

    /** The relevance that best describes the final result: re-rank relevance when re-ranked, else pre-fusion. */
    public static Double finalRelevance(Content content) {
        Double rerank = segmentDouble(content, RERANK_RELEVANCE);
        return rerank != null ? rerank : relevance(content);
    }

    public static Double segmentDouble(Content content, String key) {
        if (content == null || content.textSegment() == null || content.textSegment().metadata() == null) {
            return null;
        }
        Object raw = content.textSegment().metadata().toMap().get(key);
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw instanceof String s) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * True when no chunk reaches its own KB's weak-hit threshold (stamped under
     * {@link #WEAK_HIT_THRESHOLD_KEY}, default {@link #WEAK_HIT_THRESHOLD}) — so a turn fusing several KBs
     * judges each chunk by the KB it came from. Empty = weak; chunks without any relevance = null (no verdict).
     */
    public static Boolean weakHit(Collection<Content> contents) {
        if (contents == null || contents.isEmpty()) {
            return Boolean.TRUE;
        }
        boolean anyScored = false;
        for (Content c : contents) {
            Double r = finalRelevance(c);
            if (r == null) {
                continue;
            }
            anyScored = true;
            Double threshold = segmentDouble(c, WEAK_HIT_THRESHOLD_KEY);
            if (r >= (threshold == null ? WEAK_HIT_THRESHOLD : threshold)) {
                return Boolean.FALSE;
            }
        }
        return anyScored ? Boolean.TRUE : null;
    }

    /** Score distribution of a retrieval result (over {@link #finalRelevance}). */
    public record Stats(int count, Double max, Double min, Double mean, Double median, boolean weakHit) {

        public static Stats of(Collection<Content> contents) {
            return of(contents, WEAK_HIT_THRESHOLD);
        }

        public static Stats of(Collection<Content> contents, double weakHitThreshold) {
            List<Double> values = new ArrayList<>();
            if (contents != null) {
                for (Content c : contents) {
                    Double r = finalRelevance(c);
                    if (r != null) {
                        values.add(r);
                    }
                }
            }
            int count = contents == null ? 0 : contents.size();
            if (values.isEmpty()) {
                // Nothing came back (or nothing carries a relevance): weak only when nothing came back.
                return new Stats(count, null, null, null, null, count == 0);
            }
            values.sort(Double::compare);
            double max = values.get(values.size() - 1);
            double min = values.get(0);
            double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            int mid = values.size() / 2;
            double median = values.size() % 2 == 1 ? values.get(mid) : (values.get(mid - 1) + values.get(mid)) / 2;
            return new Stats(count, max, min, mean, median, max < weakHitThreshold);
        }
    }
}
