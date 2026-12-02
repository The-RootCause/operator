package com.platform.application.knowledge;

import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The single vector-removal routine every path uses: source delete ({@link KbSourceService}), the
 * gitless merge's source sync and KB delete, KB delete, environment delete, and reindex (both the
 * per-source replace and the orphan purge). Pure (no Spring), so each store behaviour is unit-tested
 * against a mocked {@link EmbeddingStore}.
 *
 * <p><b>What ingestion tags</b> ({@code KnowledgeIngestionService.ingestSource}): every vector
 * carries {@code sourceId} (the {@code kb_sources.id}), {@code sourceUri} and
 * {@link KnowledgeRetrievalService#KB_METADATA_KEY knowledgeBaseId}. The built-in store has one table
 * per KB, so a filter there is {@code sourceId} only; a vector database collection is shared by
 * every KB of the environment, so a filter there is always {@code knowledgeBaseId AND ...}.
 *
 * <p><b>Strategy, in order</b> ({@link #remove}):
 * <ol>
 *   <li>{@code EmbeddingStore.removeAll(Filter)} — native filtered delete. Supported in LangChain4j
 *       1.20.0-beta30 by pgvector, Qdrant, Weaviate (not {@code isNotIn}), Chroma, Milvus,
 *       Elasticsearch, OpenSearch, MongoDB Atlas, Azure AI Search, MariaDB, Oracle, Infinispan,
 *       Tablestore (verified with {@code javap} on the pinned jars).</li>
 *   <li>No filtered delete (Pinecone, Cassandra, Astra DB, Couchbase, Azure Cosmos NoSQL / Mongo
 *       vCore; or a filter the store's mapper rejects): <b>remove by ids</b> — search with the same
 *       filter (a constant probe vector, {@code minScore 0}), {@code removeAll(ids)} the matches,
 *       repeat until no match is left. These stores filter searches natively, so the loop is
 *       complete.</li>
 *   <li>Neither (Vespa: only {@code removeAll()} of the whole collection, which other KBs share):
 *       {@link Outcome#UNSUPPORTED}. Callers then mark the KB {@code needsReindex}; retrieval's
 *       live-source filter ({@link KnowledgeRetrievalService#liveSourcesOnly}) keeps the stale
 *       vectors out of every answer.</li>
 * </ol>
 * A connectivity/other failure is {@link Outcome#FAILED} — logged, never thrown.
 */
public final class KbVectorRemoval {

    private static final Logger log = LoggerFactory.getLogger(KbVectorRemoval.class);

    /** Metadata key ingestion writes on every vector: the {@code kb_sources.id} it came from. */
    public static final String SOURCE_METADATA_KEY = "sourceId";

    /** The only table names {@code KnowledgeRetrievalService} ever generates for the built-in store. */
    public static final Pattern BUILT_IN_TABLE = Pattern.compile("kb_vectors_[0-9a-f]{32}");

    static final int SEARCH_BATCH = 100;
    static final int MAX_ROUNDS = 1_000;

    public enum Outcome {
        /** Native filtered delete ran. */
        REMOVED,
        /** Removed by ids found through a filtered search. */
        REMOVED_BY_IDS,
        /** The store can neither delete by filter nor by id. */
        UNSUPPORTED,
        /** The store failed (unreachable, ...). */
        FAILED;

        public boolean removed() {
            return this == REMOVED || this == REMOVED_BY_IDS;
        }
    }

    private KbVectorRemoval() {
    }

    /** One source's vectors: {@code sourceId == id}, scoped by {@code knowledgeBaseId} in a shared collection. */
    public static Filter sourceFilter(KnowledgeBaseEntity kb, UUID sourceId) {
        Filter bySource = MetadataFilterBuilder.metadataKey(SOURCE_METADATA_KEY).isEqualTo(sourceId.toString());
        Filter kbScope = KnowledgeRetrievalService.kbFilter(kb);
        return kbScope == null ? bySource : Filter.and(kbScope, bySource);
    }

    /**
     * Every vector of the KB whose {@code sourceId} is not one of {@code liveSourceIds} (orphans of
     * deleted sources). With no live source that's the whole KB: {@code null} for the built-in
     * per-KB table (= {@code removeAll()}), the {@code knowledgeBaseId} filter in a shared collection.
     */
    public static Filter orphanFilter(KnowledgeBaseEntity kb, Collection<UUID> liveSourceIds) {
        Filter kbScope = KnowledgeRetrievalService.kbFilter(kb);
        if (liveSourceIds.isEmpty()) {
            return kbScope;
        }
        Filter notLive = MetadataFilterBuilder.metadataKey(SOURCE_METADATA_KEY)
                .isNotIn(liveSourceIds.stream().map(UUID::toString).toList());
        return kbScope == null ? notLive : Filter.and(kbScope, notLive);
    }

    /**
     * Removes every vector matching {@code filter} ({@code null} = the whole store, only ever the
     * built-in per-KB table). See the class javadoc for the fallback order.
     *
     * @param dimension the store's vector dimension, needed for the remove-by-ids probe; null/0
     *                  disables that fallback
     */
    public static Outcome remove(EmbeddingStore<TextSegment> store, Filter filter, Integer dimension) {
        try {
            if (filter == null) {
                store.removeAll();
            } else {
                store.removeAll(filter);
            }
            return Outcome.REMOVED;
        } catch (UnsupportedFeatureException | UnsupportedOperationException | IllegalArgumentException e) {
            log.debug("Vector store can't delete by this filter ({}); falling back to remove-by-ids", e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Vector removal failed: {}", e.getMessage());
            return Outcome.FAILED;
        }
        if (filter == null || dimension == null || dimension <= 0) {
            return Outcome.UNSUPPORTED;
        }
        return removeBySearch(store, filter, dimension);
    }

    private static Outcome removeBySearch(EmbeddingStore<TextSegment> store, Filter filter, int dimension) {
        float[] vector = new float[dimension];
        Arrays.fill(vector, (float) (1.0 / Math.sqrt(dimension)));
        Embedding probe = Embedding.from(vector);
        Set<String> removed = new HashSet<>();
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                List<String> ids = store.search(EmbeddingSearchRequest.builder()
                                .queryEmbedding(probe).maxResults(SEARCH_BATCH).minScore(0.0).filter(filter).build())
                        .matches().stream()
                        .map(EmbeddingMatch::embeddingId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
                if (ids.isEmpty()) {
                    return Outcome.REMOVED_BY_IDS;
                }
                if (removed.containsAll(ids)) {
                    // Deletes not visible to search yet (eventually consistent stores): they were issued.
                    return Outcome.REMOVED_BY_IDS;
                }
                store.removeAll(ids);
                removed.addAll(ids);
            }
            log.warn("Vector removal by ids stopped after {} rounds ({} vectors removed)", MAX_ROUNDS, removed.size());
            return Outcome.REMOVED_BY_IDS;
        } catch (UnsupportedFeatureException | UnsupportedOperationException e) {
            return Outcome.UNSUPPORTED;
        } catch (RuntimeException e) {
            log.warn("Vector removal by ids failed after {} vectors: {}", removed.size(), e.getMessage());
            return Outcome.FAILED;
        }
    }
}
