package com.platform.langchain4j.retrieval;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RRF fusion, per-retriever normalisation, minRelevance filtering and weak_hit (docs/retrieval.md). */
class RetrievalFusionAndRelevanceTest {

    private static Content vector(String id, String text, double storeScore) {
        return Content.from(TextSegment.from(text, new Metadata().put("sourceId", "s-" + id)),
                Map.of(ContentMetadata.EMBEDDING_ID, id, ContentMetadata.SCORE, storeScore));
    }

    private static Content keyword(String id, String text, double normalisedRank) {
        return Content.from(TextSegment.from(text, new Metadata().put(RetrievalRelevance.KEYWORD_SCORE, normalisedRank)),
                Map.of(ContentMetadata.EMBEDDING_ID, id));
    }

    private static List<String> texts(List<Content> contents) {
        return contents.stream().map(c -> c.textSegment().text()).toList();
    }

    // ------------------------------------------------------------------ normalisation

    @Test
    void vectorRelevanceIsCosineFromTheStoresHalfShiftedScore() {
        assertEquals(1.0, RetrievalRelevance.vector(1.0), 1e-9);
        assertEquals(0.0, RetrievalRelevance.vector(0.5), 1e-9); // orthogonal
        assertEquals(0.0, RetrievalRelevance.vector(0.2), 1e-9); // opposite: clamped
        assertEquals(0.6, RetrievalRelevance.vector(0.8), 1e-9);
    }

    @Test
    void keywordRelevanceIsClampedAndRerankLogitsGoThroughASigmoid() {
        assertEquals(0.25, RetrievalRelevance.keyword(0.25), 1e-9);
        assertEquals(1.0, RetrievalRelevance.keyword(3.0), 1e-9);
        assertEquals(0.9, RetrievalRelevance.rerank(0.9), 1e-9); // already 0..1: kept
        assertEquals(0.0, RetrievalRelevance.rerank(0.0), 1e-9);
        assertEquals(0.5, RetrievalRelevance.rerank(-1e-12), 1e-9);
        assertTrue(RetrievalRelevance.rerank(6.0) > 0.99);
        assertTrue(RetrievalRelevance.rerank(-6.0) < 0.01);
    }

    @Test
    void scoringAnnotatesEachHitWithoutChangingOrderOrText() {
        List<Content> raw = List.of(vector("a", "alpha", 0.9), vector("b", "beta", 0.7));

        List<Content> scored = RelevanceScoringRetriever.score(raw, RetrievalRelevance.SOURCE_VECTOR, null);

        assertEquals(List.of("alpha", "beta"), texts(scored));
        assertEquals(0.8, RetrievalRelevance.relevance(scored.get(0)), 1e-9);
        assertEquals(0.4, RetrievalRelevance.relevance(scored.get(1)), 1e-9);
        assertEquals("vector", scored.get(0).textSegment().metadata().getString(RetrievalRelevance.SOURCE));
        assertEquals("s-a", scored.get(0).textSegment().metadata().getString("sourceId"));
        assertEquals(0.9, (Double) scored.get(0).metadata().get(ContentMetadata.SCORE), 1e-9);
    }

    @Test
    void minRelevanceDropsHitsBelowTheFloorPerRetriever() {
        List<Content> raw = List.of(vector("a", "alpha", 0.9), vector("b", "beta", 0.7), vector("c", "gamma", 0.55));

        assertEquals(List.of("alpha"), texts(RelevanceScoringRetriever.score(raw, RetrievalRelevance.SOURCE_VECTOR, 0.5)));
        assertEquals(List.of("alpha", "beta"), texts(RelevanceScoringRetriever.score(raw, RetrievalRelevance.SOURCE_VECTOR, 0.39)));
        assertEquals(List.of(), texts(RelevanceScoringRetriever.score(raw, RetrievalRelevance.SOURCE_VECTOR, 0.95)));

        List<Content> kw = List.of(keyword("k", "kappa", 0.3));
        assertEquals(List.of(), texts(RelevanceScoringRetriever.score(kw, RetrievalRelevance.SOURCE_KEYWORD, 0.31)));
        assertEquals(List.of("kappa"), texts(RelevanceScoringRetriever.score(kw, RetrievalRelevance.SOURCE_KEYWORD, 0.3)));
    }

    // ------------------------------------------------------------------ RRF

    @Test
    void rrfRewardsChunksBothRetrieversFoundAndMergesThem() {
        List<Content> v = RelevanceScoringRetriever.score(
                List.of(vector("a", "alpha", 0.9), vector("b", "beta", 0.85), vector("c", "gamma", 0.8)), "vector", null);
        List<Content> k = RelevanceScoringRetriever.score(
                List.of(keyword("c", "gamma", 0.7), keyword("d", "delta", 0.6)), "keyword", null);

        List<Content> fused = ReciprocalRankFusion.fuse(List.of(v, k), 60, 10);

        // gamma: 1/63 + 1/61 beats alpha's 1/61 alone.
        assertEquals(List.of("gamma", "alpha", "beta", "delta"), texts(fused));
        Content gamma = fused.get(0);
        assertEquals("vector+keyword", gamma.textSegment().metadata().getString(RetrievalRelevance.SOURCE));
        assertEquals(1.0 / 63 + 1.0 / 61, RetrievalRelevance.segmentDouble(gamma, RetrievalRelevance.RRF_SCORE), 1e-12);
        // Max of the per-retriever normalised relevances: keyword 0.7 > vector 0.6.
        assertEquals(0.7, RetrievalRelevance.relevance(gamma), 1e-9);
        // The vector score survives fusion so the payload still shows it.
        assertEquals(0.8, (Double) gamma.metadata().get(ContentMetadata.SCORE), 1e-9);
        assertNull(fused.get(3).metadata().get(ContentMetadata.SCORE));
    }

    @Test
    void rrfRespectsTheLimitAndDedupesByTextWithoutIds() {
        Content x1 = Content.from("same text");
        Content x2 = Content.from("same text");
        Content y = Content.from("other");
        List<Content> fused = ReciprocalRankFusion.fuse(List.of(List.of(x1, y), List.of(x2)), 60, 1);
        assertEquals(List.of("same text"), texts(fused));
    }

    // ------------------------------------------------------------------ hybrid fail-open

    @Test
    void hybridFallsBackToVectorHitsWhenKeywordSearchFails() {
        List<Content> v = List.of(vector("a", "alpha", 0.9), vector("b", "beta", 0.8));
        HybridContentRetriever hybrid = new HybridContentRetriever(q -> v, q -> {
            throw new IllegalStateException("no such table");
        }, 60, 1);
        assertEquals(List.of("alpha"), texts(hybrid.retrieve(Query.from("x"))));
    }

    // ------------------------------------------------------------------ weak_hit

    @Test
    void weakHitWhenEmptyOrBestRelevanceBelowHalf() {
        assertTrue(RetrievalRelevance.Stats.of(List.of()).weakHit());

        List<Content> weak = RelevanceScoringRetriever.score(List.of(vector("a", "alpha", 0.7)), "vector", null); // 0.4
        RetrievalRelevance.Stats w = RetrievalRelevance.Stats.of(weak);
        assertTrue(w.weakHit());
        assertEquals(0.4, w.max(), 1e-9);

        List<Content> strong = RelevanceScoringRetriever.score(
                List.of(vector("a", "alpha", 0.9), vector("b", "beta", 0.7), vector("c", "gamma", 0.6)), "vector", null);
        RetrievalRelevance.Stats s = RetrievalRelevance.Stats.of(strong);
        assertFalse(s.weakHit());
        assertEquals(0.8, s.max(), 1e-9);
        assertEquals(0.2, s.min(), 1e-9);
        assertEquals(0.4, s.median(), 1e-9);
        assertEquals((0.8 + 0.4 + 0.2) / 3, s.mean(), 1e-9);
    }

    @Test
    void rerankRelevanceWinsOverPreFusionRelevanceForWeakHit() {
        Content c = RelevanceScoringRetriever.score(List.of(vector("a", "alpha", 0.95)), "vector", null).get(0);
        Content reranked = RetrievalRelevance.withSegmentMetadata(c, Map.of(RetrievalRelevance.RERANK_RELEVANCE, 0.1));
        assertEquals(0.1, RetrievalRelevance.finalRelevance(reranked), 1e-9);
        assertTrue(RetrievalRelevance.Stats.of(List.of(reranked)).weakHit());
    }

    @Test
    void contentWithoutScoresIsNotFlaggedWeak() {
        assertFalse(RetrievalRelevance.Stats.of(List.of(Content.from("legacy"))).weakHit());
    }

    @Test
    void weakHitThresholdIsPerKbAndJudgedPerChunkAcrossFusedResults() {
        List<Content> a = RelevanceScoringRetriever.score(List.of(vector("a", "alpha", 0.8)), "vector", null); // 0.6
        assertTrue(RetrievalRelevance.Stats.of(a, 0.7).weakHit());
        assertFalse(RetrievalRelevance.Stats.of(a, 0.5).weakHit());

        // A strict KB (0.7) and a lenient one (0.5), both returning 0.6: the turn isn't weak.
        List<Content> strict = RetrievalStatsRetriever.stamp(a, 0.7);
        List<Content> lenient = RetrievalStatsRetriever.stamp(
                RelevanceScoringRetriever.score(List.of(vector("b", "beta", 0.8)), "vector", null), 0.5);
        assertTrue(RetrievalRelevance.weakHit(strict));
        assertFalse(RetrievalRelevance.weakHit(lenient));
        assertFalse(RetrievalRelevance.weakHit(List.of(strict.get(0), lenient.get(0))));
        assertTrue(RetrievalRelevance.weakHit(List.of()));
        // The default threshold isn't stamped, so chunks stay untouched.
        assertTrue(lenient.get(0).textSegment().metadata().getString(RetrievalRelevance.WEAK_HIT_THRESHOLD_KEY) == null);
    }
}
