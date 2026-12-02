package com.platform.langchain4j.retrieval;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion (Cormack, Clarke &amp; Büttcher 2009): each list contributes
 * {@code 1 / (k + rank)} (rank 1-based) for every chunk it contains; chunks are ordered by the sum.
 * Rank-based, so the incomparable raw scores of the vector and keyword retrievers never meet.
 *
 * <p>A chunk found by several lists is merged into one: the first occurrence's content is kept,
 * its {@link RetrievalRelevance#RELEVANCE} becomes the max of the lists' normalised relevances and
 * {@link RetrievalRelevance#SOURCE} lists every retriever that found it. The fused score is written
 * to {@link RetrievalRelevance#RRF_SCORE}. Identity = the store's embedding id, else the text.
 */
public final class ReciprocalRankFusion {

    /** The constant from the original paper; dampens the weight of the very top ranks. */
    public static final int DEFAULT_K = 60;

    private ReciprocalRankFusion() {
    }

    public static List<Content> fuse(List<List<Content>> lists, int k, int limit) {
        int kk = Math.max(1, k);
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (List<Content> list : lists) {
            if (list == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                Content c = list.get(i);
                String key = key(c);
                Entry e = byKey.computeIfAbsent(key, x -> new Entry(c));
                e.score += 1.0 / (kk + i + 1);
                Double rel = RetrievalRelevance.relevance(c);
                if (rel != null && (e.relevance == null || rel > e.relevance)) {
                    e.relevance = rel;
                }
                String source = source(c);
                if (source != null && !e.sources.contains(source)) {
                    e.sources.add(source);
                }
                Double keywordScore = RetrievalRelevance.segmentDouble(c, RetrievalRelevance.KEYWORD_SCORE);
                if (keywordScore != null) {
                    e.keywordScore = keywordScore;
                }
                if (e.vectorScore == null && c.metadata() != null && c.metadata().get(ContentMetadata.SCORE) instanceof Number n) {
                    e.vectorScore = n.doubleValue();
                }
            }
        }
        List<Entry> entries = new ArrayList<>(byKey.values());
        entries.sort(Comparator.comparingDouble((Entry e) -> e.score).reversed());
        List<Content> out = new ArrayList<>();
        for (Entry e : entries) {
            if (out.size() >= Math.max(1, limit)) {
                break;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            values.put(RetrievalRelevance.RRF_SCORE, e.score);
            if (e.relevance != null) {
                values.put(RetrievalRelevance.RELEVANCE, e.relevance);
            }
            if (!e.sources.isEmpty()) {
                values.put(RetrievalRelevance.SOURCE, String.join("+", e.sources.stream().sorted(
                        Comparator.comparing((String s) -> RetrievalRelevance.SOURCE_VECTOR.equals(s) ? 0 : 1)).toList()));
            }
            if (e.keywordScore != null) {
                values.put(RetrievalRelevance.KEYWORD_SCORE, e.keywordScore);
            }
            Content fused = RetrievalRelevance.withSegmentMetadata(e.first, values);
            if (e.vectorScore != null && fused.metadata() != null && !fused.metadata().containsKey(ContentMetadata.SCORE)) {
                Map<ContentMetadata, Object> md = new HashMap<>(fused.metadata());
                md.put(ContentMetadata.SCORE, e.vectorScore);
                fused = Content.from(fused.textSegment(), md);
            }
            out.add(fused);
        }
        return out;
    }

    static String key(Content c) {
        Object id = c.metadata() == null ? null : c.metadata().get(ContentMetadata.EMBEDDING_ID);
        if (id != null) {
            return "id:" + id;
        }
        return "text:" + (c.textSegment() == null ? "" : c.textSegment().text());
    }

    private static String source(Content c) {
        if (c.textSegment() == null || c.textSegment().metadata() == null) {
            return null;
        }
        String s = c.textSegment().metadata().getString(RetrievalRelevance.SOURCE);
        return s == null || s.isBlank() ? null : s;
    }

    private static final class Entry {
        final Content first;
        double score;
        Double relevance;
        Double keywordScore;
        Double vectorScore;
        final List<String> sources = new ArrayList<>();

        Entry(Content first) {
            this.first = first;
        }
    }
}
