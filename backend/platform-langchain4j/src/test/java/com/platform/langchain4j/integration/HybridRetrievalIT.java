package com.platform.langchain4j.integration;

import com.platform.domain.integration.RetrievalSettings;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.retrieval.KeywordSearch;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactoryImpl;
import com.platform.langchain4j.retrieval.RetrievalRelevance;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hybrid retrieval against a real pgvector table (the built-in store's schema): Postgres full-text
 * keyword search, RRF fusion with the vector side, and the opt-in guarantee that vector mode with
 * no new settings returns exactly what the plain {@code EmbeddingStoreContentRetriever} returned.
 */
@Testcontainers
class HybridRetrievalIT {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    private static final String TABLE = "kb_vectors_hybrid_test";
    private static final ProbeEmbeddingModel EMBEDDINGS = new ProbeEmbeddingModel(64);
    private static EmbeddingStoreFactoryImpl factory;
    private static EmbeddingStore<TextSegment> store;

    private static final List<String> PASSAGES = List.of(
            "To reset your password open Settings and choose Security.",
            "Invoices are emailed on the first business day of each month.",
            "Error code ZX-4471 means the payment provider rejected the card.",
            "Our support team answers within one business day.",
            "The office is closed on public holidays.",
            // Only stopwords in common with most questions: under `simple` it used to outrank real matches.
            "It is the start of the end of the story of the year and it is what it is.");

    @BeforeAll
    static void seed() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        factory = new EmbeddingStoreFactoryImpl(ds, List.of());
        store = factory.create(VectorDatabaseSpec.builtIn(), TABLE, EMBEDDINGS.dimension(), StoreMode.WRITE);
        for (String p : PASSAGES) {
            TextSegment segment = TextSegment.from(p, new Metadata().put("knowledgeBaseId", "kb-1"));
            store.add(EMBEDDINGS.embed(segment).content(), segment);
        }
    }

    private static KeywordSearch keyword(String language) {
        return factory.keywordSearch(VectorDatabaseSpec.builtIn(), TABLE, language, null, null).orElseThrow();
    }

    private static List<String> texts(List<Content> contents) {
        return contents.stream().map(c -> c.textSegment().text()).toList();
    }

    @Test
    void keywordSearchRanksExactTermsAndCarriesEmbeddingIds() {
        List<Content> hits = keyword("simple").search("what does ZX-4471 mean?", 5);
        assertEquals(PASSAGES.get(2), hits.get(0).textSegment().text());
        Double score = RetrievalRelevance.segmentDouble(hits.get(0), RetrievalRelevance.KEYWORD_SCORE);
        assertTrue(score != null && score > 0 && score < 1);
        assertTrue(hits.get(0).metadata().containsKey(dev.langchain4j.rag.content.ContentMetadata.EMBEDDING_ID));
        assertEquals("kb-1", hits.get(0).textSegment().metadata().getString("knowledgeBaseId"));
    }

    @Test
    void keywordSearchHonoursTheMetadataFilterAndStemming() {
        assertEquals(List.of(), factory.keywordSearch(VectorDatabaseSpec.builtIn(), TABLE, "simple", "knowledgeBaseId", "other-kb")
                .orElseThrow().search("password", 5));
        // english config stems "invoicing" → "invoic", matching "Invoices".
        assertEquals(PASSAGES.get(1), keyword("english").search("invoicing schedule", 5).get(0).textSegment().text());
    }

    @Test
    void simpleKeywordSearchIgnoresStopwordOnlyMatches() {
        List<Content> hits = keyword("simple").search("What is the policy of the office on holidays?", 5);
        assertEquals(List.of(PASSAGES.get(4)), texts(hits));
        // A question made only of stopwords has nothing to match on.
        assertEquals(List.of(), keyword("simple").search("what is it of the", 5));
        // A language configuration drops its own stopwords, as before.
        assertEquals(List.of(PASSAGES.get(4)), texts(keyword("english").search("What is the policy of the office on holidays?", 5)));
    }

    @Test
    void hybridNeverRanksAStopwordOnlyChunkAsAKeywordHit() {
        RetrievalSettings hybrid = new RetrievalSettings(3, 0.99, null, 50, 5, null, "hybrid", null, null, null, RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        List<Content> fused = new KnowledgeRetrieverFactoryImpl()
                .retrieverFor("kb", store, EMBEDDINGS, hybrid, null, null, keyword("simple"))
                .retrieve(Query.from("What is the policy of the office on holidays?"));
        assertEquals(PASSAGES.get(4), fused.get(0).textSegment().text());
        assertTrue(fused.stream().noneMatch(c -> c.textSegment().text().equals(PASSAGES.get(5))));
    }

    @Test
    void vectorModeWithoutNewSettingsReturnsExactlyThePlainRetrieverResult() {
        RetrievalSettings defaults = RetrievalSettings.defaults();
        Query query = Query.from("how do I reset my password");
        List<Content> plain = EmbeddingStoreContentRetriever.builder().embeddingStore(store).embeddingModel(EMBEDDINGS)
                .maxResults(defaults.topK()).minScore(defaults.minScore()).build().retrieve(query);

        List<Content> pipeline = new KnowledgeRetrieverFactoryImpl()
                .retrieverFor("kb", store, EMBEDDINGS, defaults, null, null, keyword("simple"))
                .retrieve(query);

        assertEquals(texts(plain), texts(pipeline));
        for (int i = 0; i < plain.size(); i++) {
            assertEquals(plain.get(i).metadata().get(dev.langchain4j.rag.content.ContentMetadata.SCORE),
                    pipeline.get(i).metadata().get(dev.langchain4j.rag.content.ContentMetadata.SCORE));
        }
    }

    @Test
    void hybridFindsAKeywordOnlyMatchTheVectorFloorDropped() {
        RetrievalSettings vectorOnly = new RetrievalSettings(3, 0.99, null, 50, 5, null, "vector", null, null, null, RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        RetrievalSettings hybrid = new RetrievalSettings(3, 0.99, null, 50, 5, null, "hybrid", null, null, null, RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        Query query = Query.from("card rejected ZX-4471");

        List<Content> vector = new KnowledgeRetrieverFactoryImpl()
                .retrieverFor("kb", store, EMBEDDINGS, vectorOnly, null, null, keyword("simple")).retrieve(query);
        List<Content> fused = new KnowledgeRetrieverFactoryImpl()
                .retrieverFor("kb", store, EMBEDDINGS, hybrid, null, null, keyword("simple")).retrieve(query);

        assertEquals(List.of(), vector);
        assertEquals(PASSAGES.get(2), fused.get(0).textSegment().text());
        assertEquals("keyword", fused.get(0).textSegment().metadata().getString(RetrievalRelevance.SOURCE));
        assertTrue(RetrievalRelevance.segmentDouble(fused.get(0), RetrievalRelevance.RRF_SCORE) > 0);
    }

    @Test
    void hybridOnAStoreWithoutKeywordSearchStaysVectorOnly() {
        RetrievalSettings hybrid = new RetrievalSettings(3, 0.0, null, 50, 5, null, "hybrid", null, null, null, RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        Query query = Query.from("reset password");
        List<Content> withoutKeyword = new KnowledgeRetrieverFactoryImpl()
                .retrieverFor("kb", store, EMBEDDINGS, hybrid, null, null, null).retrieve(query);
        assertTrue(withoutKeyword.stream().allMatch(c -> "vector".equals(c.textSegment().metadata().getString(RetrievalRelevance.SOURCE))));
    }
}
