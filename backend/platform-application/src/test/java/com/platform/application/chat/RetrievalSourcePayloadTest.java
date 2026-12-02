package com.platform.application.chat;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Timeline {@code kb_retrieval.sources[*]} must carry the vector and rerank scores. */
class RetrievalSourcePayloadTest {

    @Test
    void carriesVectorAndRerankScores() {
        Content content = Content.from(
                TextSegment.from("Refunds take 5 days.", Metadata.from("sourceUri", "faq.md")),
                Map.of(ContentMetadata.SCORE, 0.83, ContentMetadata.RERANKED_SCORE, 0.97f));

        Map<String, Object> payload = RetrievalSourcePayload.of(content);

        assertEquals("Refunds take 5 days.", payload.get("text"));
        assertEquals(0.83, (Double) payload.get("score"), 1e-9);
        assertEquals(0.97, (Double) payload.get("rerankScore"), 1e-6);
        assertEquals("faq.md", ((Map<?, ?>) payload.get("metadata")).get("sourceUri"));
    }

    @Test
    void scoresAreNullWhenNotReranked() {
        Content content = Content.from(TextSegment.from("x"), Map.of(ContentMetadata.SCORE, 0.5));

        Map<String, Object> payload = RetrievalSourcePayload.of(content);

        assertEquals(0.5, (Double) payload.get("score"), 1e-9);
        assertNull(payload.get("rerankScore"));
        assertNull(RetrievalSourcePayload.of(Content.from("plain")).get("score"));
    }

    @Test
    void liftsRelevanceOutOfMetadataAndFlagsWeakHits() {
        Content strong = Content.from(TextSegment.from("a", new Metadata().put("sourceUri", "x.md")
                        .put(com.platform.langchain4j.retrieval.RetrievalRelevance.RELEVANCE, 0.8)
                        .put(com.platform.langchain4j.retrieval.RetrievalRelevance.SOURCE, "vector+keyword")),
                Map.of(ContentMetadata.SCORE, 0.9));
        Map<String, Object> payload = RetrievalSourcePayload.of(strong);
        assertEquals(0.8, (Double) payload.get("relevance"), 1e-9);
        assertEquals("vector+keyword", payload.get("retrievalSource"));
        assertEquals(Map.of("sourceUri", "x.md"), payload.get("metadata"));
        assertEquals(Boolean.FALSE, RetrievalSourcePayload.weakHit(java.util.List.of(strong)));

        Content weak = Content.from(TextSegment.from("b", new Metadata()
                .put(com.platform.langchain4j.retrieval.RetrievalRelevance.RELEVANCE, 0.3)));
        assertEquals(Boolean.TRUE, RetrievalSourcePayload.weakHit(java.util.List.of(weak)));
        // Legacy contents without a relevance: no verdict.
        assertNull(RetrievalSourcePayload.weakHit(java.util.List.of(Content.from("plain"))));
    }
}
