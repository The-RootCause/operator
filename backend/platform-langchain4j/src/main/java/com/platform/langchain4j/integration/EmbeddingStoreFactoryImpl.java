package com.platform.langchain4j.integration;

import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.adapters.PgVectorAdapter;
import com.platform.langchain4j.integration.adapters.VectorStoreAdapter;
import com.platform.langchain4j.retrieval.KeywordSearch;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Generic vector database runtime over LangChain4j's {@link EmbeddingStore}: the built-in store
 * (PgVectorEmbeddingStore on the platform DataSource, one table per KB) plus one
 * {@link VectorStoreAdapter} bean per external provider (Spring collects them). Also runs the
 * provider-agnostic round-trip test. Read-mode stores are cached per connection id + version +
 * credential + collection.
 */
@Component
public class EmbeddingStoreFactoryImpl implements EmbeddingStoreFactory {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingStoreFactoryImpl.class);

    /** The 3 fixed round-trip passages; #0 must win the search, #2 is the filter target. */
    static final List<String> SAMPLE_PASSAGES = List.of(
            "Refunds reach your card within 5-10 business days.",
            "You can return most items within 30 days.",
            "Rückerstattungen dauern in Deutschland 5 bis 10 Werktage.");
    static final String SAMPLE_QUERY = "How long do refunds take";
    static final String SAMPLE_TAG_KEY = "platformSample";

    private final DataSource platformDataSource;
    private final Map<VectorDatabaseProvider, VectorStoreAdapter> adapters = new EnumMap<>(VectorDatabaseProvider.class);
    private final Map<String, EmbeddingStore<TextSegment>> readStores = new ConcurrentHashMap<>();
    public EmbeddingStoreFactoryImpl(DataSource platformDataSource, List<VectorStoreAdapter> adapters) {
        this.platformDataSource = platformDataSource;
        adapters.forEach(a -> this.adapters.put(a.provider(), a));
    }

    @Override
    public boolean supports(VectorDatabaseProvider provider) {
        return provider == VectorDatabaseProvider.PGVECTOR_BUILTIN || adapters.containsKey(provider);
    }

    @Override
    public String normalizeCollection(VectorDatabaseProvider provider, String name) {
        if (provider == VectorDatabaseProvider.PGVECTOR_BUILTIN) {
            return name;
        }
        return adapter(provider).normalizeCollection(name);
    }

    @Override
    public Set<Similarity> similarities(VectorDatabaseProvider provider) {
        return provider == VectorDatabaseProvider.PGVECTOR_BUILTIN ? Set.of(Similarity.COSINE) : adapter(provider).similarities();
    }

    /** Always true: stores without native filtering are wrapped in {@link ClientSideFilteringEmbeddingStore}. */
    @Override
    public boolean supportsMetadataFilter(VectorDatabaseProvider provider) {
        return true;
    }

    private VectorStoreAdapter adapter(VectorDatabaseProvider provider) {
        VectorStoreAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new IllegalArgumentException(label(provider) + " is not available yet");
        }
        return adapter;
    }

    // ------------------------------------------------------------------ stores

    @Override
    public EmbeddingStore<TextSegment> create(VectorDatabaseSpec spec, String collection, int dimension, StoreMode mode) {
        if (spec.isBuiltIn()) {
            return PgVectorEmbeddingStore.datasourceBuilder()
                    .datasource(platformDataSource)
                    .table(collection)
                    .dimension(dimension)
                    .createTable(mode != StoreMode.READ)
                    .dropTableFirst(mode == StoreMode.REBUILD)
                    .build();
        }
        VectorStoreAdapter adapter = adapter(spec.provider());
        if (mode == StoreMode.READ && spec.id() != null) {
            String key = spec.id() + "@" + spec.updatedAt() + "#" + Objects.hashCode(spec.credential()) + "/" + collection + "/" + dimension;
            return readStores.computeIfAbsent(key, k -> buildOrThrow(adapter, spec, collection, dimension, false));
        }
        return buildOrThrow(adapter, spec, collection, dimension, mode != StoreMode.READ);
    }

    private static EmbeddingStore<TextSegment> buildOrThrow(VectorStoreAdapter adapter, VectorDatabaseSpec spec, String collection,
                                                            int dimension, boolean create) {
        try {
            EmbeddingStore<TextSegment> store = adapter.build(spec, collection, dimension, create);
            return adapter.supportsMetadataFilter() ? store : new ClientSideFilteringEmbeddingStore(store);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(label(spec.provider()) + ": " + ConnectionTests.describe(label(spec.provider()), unwrap(e)), e);
        }
    }

    @Override
    public Optional<KeywordSearch> keywordSearch(
            VectorDatabaseSpec spec, String collection, String language, String metadataKey, String metadataValue) {
        if (spec.isBuiltIn()) {
            return Optional.of(new PgFullTextSearch(platformDataSource, collection, language, metadataKey, metadataValue));
        }
        if (spec.provider() == VectorDatabaseProvider.PGVECTOR) {
            return Optional.of(new PgFullTextSearch(
                    PgVectorAdapter.dataSource(spec), collection, language, metadataKey, metadataValue));
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ round trip

    @Override
    public RoundTripResult roundTrip(VectorDatabaseSpec spec, String collection, int dimension, boolean createCollection,
                                     MetadataField filterField) {
        String label = label(spec.provider());
        List<RoundTripResult.Step> steps = new ArrayList<>();
        List<RoundTripResult.SampleHit> hits = new ArrayList<>();
        ProbeEmbeddingModel probe = new ProbeEmbeddingModel(Math.max(dimension, 2));
        List<String> ids = SAMPLE_PASSAGES.stream().map(p -> UUID.randomUUID().toString()).toList();
        List<TextSegment> samples = new ArrayList<>();
        for (int i = 0; i < SAMPLE_PASSAGES.size(); i++) {
            Metadata metadata = new Metadata().put(SAMPLE_TAG_KEY, "s" + i);
            if (filterField != null) {
                putSampleValue(metadata, filterField, i);
            }
            samples.add(TextSegment.from(SAMPLE_PASSAGES.get(i), metadata));
        }
        boolean filters = supportsMetadataFilter(spec.provider());
        Holder<EmbeddingStore<TextSegment>> store = new Holder<>();
        VectorStoreAdapter adapter = spec.isBuiltIn() ? null : adapters.get(spec.provider());

        step(steps, "REACH", label, () -> {
            if (adapter == null && !spec.isBuiltIn()) {
                throw new StepFailure("unsupported", label + " is not available yet");
            }
            if (spec.isBuiltIn()) {
                try (Connection c = platformDataSource.getConnection(); Statement s = c.createStatement()) {
                    s.execute("SELECT 1");
                }
            } else {
                adapter.reach(spec);
            }
            return null;
        });
        step(steps, createCollection ? "CREATE_COLLECTION" : "CHECK_COLLECTION", label, () -> {
            if (!createCollection && adapter != null) {
                Optional<Boolean> exists = adapter.collectionExists(spec, collection);
                if (exists.isPresent() && !exists.get()) {
                    throw new StepFailure("missing", "Collection '" + collection + "' doesn't exist");
                }
            }
            store.value = spec.isBuiltIn()
                    ? create(spec, collection, dimension, createCollection ? StoreMode.WRITE : StoreMode.READ)
                    : buildOrThrow(adapter, spec, collection, dimension, createCollection);
            return null;
        });
        step(steps, "WRITE_SAMPLES", label, () -> {
            store.value.addAll(ids, probe.embedAll(samples).content(), samples);
            return null;
        });
        step(steps, "SEARCH", label, () -> {
            Embedding query = probe.embedText(SAMPLE_QUERY);
            EmbeddingSearchRequest.EmbeddingSearchRequestBuilder request = EmbeddingSearchRequest.builder()
                    .queryEmbedding(query).maxResults(3).minScore(0.0);
            if (filters) {
                request.filter(sampleFilter());
            }
            List<EmbeddingMatch<TextSegment>> matches = searchWithRetry(store.value, request.build());
            for (EmbeddingMatch<TextSegment> m : matches) {
                hits.add(new RoundTripResult.SampleHit(m.embedded().text(), m.score(), m.embedded().text().equals(SAMPLE_PASSAGES.get(0))));
            }
            if (matches.isEmpty()) {
                throw new StepFailure("empty", "Search returned nothing right after writing");
            }
            if (!matches.get(0).embedded().text().equals(SAMPLE_PASSAGES.get(0))) {
                throw new StepFailure("order", "Search didn't return the expected passage first");
            }
            return null;
        });
        if (filters) {
            step(steps, "FILTER", label, () -> {
                Filter filter = filterField == null
                        ? MetadataFilterBuilder.metadataKey(SAMPLE_TAG_KEY).isEqualTo("s2")
                        : sampleValueFilter(filterField, 2).and(sampleFilter());
                List<EmbeddingMatch<TextSegment>> matches = searchWithRetry(store.value, EmbeddingSearchRequest.builder()
                        .queryEmbedding(probe.embedText(SAMPLE_QUERY)).maxResults(3).minScore(0.0).filter(filter).build());
                if (matches.isEmpty() || !matches.stream().allMatch(m -> m.embedded().text().equals(SAMPLE_PASSAGES.get(2)))) {
                    throw new StepFailure("filter", "Filtering by " + (filterField == null ? "metadata" : filterField.name())
                            + " returned the wrong passages");
                }
                return null;
            });
        } else if (steps.stream().allMatch(s -> s.status() == RoundTripResult.Status.OK)) {
            steps.add(new RoundTripResult.Step("FILTER", RoundTripResult.Status.SKIPPED, 0, "n/a",
                    label + " doesn't support metadata filters in LangChain4j — use one knowledge base per connection"));
        } else {
            steps.add(new RoundTripResult.Step("FILTER", RoundTripResult.Status.SKIPPED, 0, null, null));
        }
        step(steps, "DELETE_SAMPLES", label, () -> {
            store.value.removeAll(ids);
            return null;
        });
        return new RoundTripResult(steps, hits);
    }

    /** Some stores (Elasticsearch/OpenSearch refresh, Milvus flush, Weaviate) are near-real-time: retry briefly. */
    private static List<EmbeddingMatch<TextSegment>> searchWithRetry(EmbeddingStore<TextSegment> store, EmbeddingSearchRequest request)
            throws InterruptedException {
        List<EmbeddingMatch<TextSegment>> matches = List.of();
        for (int attempt = 0; attempt < 6; attempt++) {
            matches = store.search(request).matches();
            if (!matches.isEmpty()) {
                return matches;
            }
            Thread.sleep(500);
        }
        return matches;
    }

    private static Filter sampleFilter() {
        return MetadataFilterBuilder.metadataKey(SAMPLE_TAG_KEY).isIn("s0", "s1", "s2");
    }

    private static void putSampleValue(Metadata metadata, MetadataField field, int i) {
        switch (normalizedType(field)) {
            case "NUMBER" -> metadata.put(field.name(), i + 1);
            case "BOOLEAN" -> metadata.put(field.name(), String.valueOf(i == 2));
            case "DATE" -> metadata.put(field.name(), "2026-01-0" + (i + 1));
            default -> metadata.put(field.name(), i == 2 ? "de" : "en");
        }
    }

    private static Filter sampleValueFilter(MetadataField field, int i) {
        return switch (normalizedType(field)) {
            case "NUMBER" -> MetadataFilterBuilder.metadataKey(field.name()).isEqualTo(i + 1);
            case "BOOLEAN" -> MetadataFilterBuilder.metadataKey(field.name()).isEqualTo(String.valueOf(i == 2));
            case "DATE" -> MetadataFilterBuilder.metadataKey(field.name()).isEqualTo("2026-01-0" + (i + 1));
            default -> MetadataFilterBuilder.metadataKey(field.name()).isEqualTo(i == 2 ? "de" : "en");
        };
    }

    private static String normalizedType(MetadataField field) {
        return field.type() == null ? "KEYWORD" : field.type().toUpperCase(Locale.ROOT);
    }

    /** Runs one step with a 10s timeout unless an earlier step failed (then SKIPPED). */
    private static void step(List<RoundTripResult.Step> steps, String key, String label, Callable<Void> body) {
        boolean failedBefore = steps.stream().anyMatch(s -> s.status() == RoundTripResult.Status.FAILED
                || (s.status() == RoundTripResult.Status.SKIPPED && s.code() == null));
        if (failedBefore) {
            steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.SKIPPED, 0, null, null));
            return;
        }
        long start = System.nanoTime();
        var future = CompletableFuture.supplyAsync(() -> {
            try {
                return body.call();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        });
        try {
            future.get(ConnectionTests.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.OK, ConnectionTests.elapsedMs(start), null, null));
        } catch (TimeoutException e) {
            future.cancel(true);
            steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.FAILED, ConnectionTests.elapsedMs(start), "timeout",
                    "Timed out after " + ConnectionTests.TIMEOUT.toSeconds() + "s — " + label + " did not respond"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.FAILED, ConnectionTests.elapsedMs(start), "error", "Interrupted"));
        } catch (ExecutionException e) {
            Throwable cause = unwrap(e);
            log.info("{} round-trip step {} failed: {}", label, key, cause.toString());
            if (cause instanceof StepFailure sf) {
                steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.FAILED, ConnectionTests.elapsedMs(start), sf.code, sf.getMessage()));
            } else if (cause instanceof UnsupportedFeatureException || cause instanceof UnsupportedOperationException) {
                steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.FAILED, ConnectionTests.elapsedMs(start), "unsupported",
                        label + " doesn't support this operation in LangChain4j"));
            } else {
                steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.FAILED, ConnectionTests.elapsedMs(start),
                        ConnectionTests.code(cause), ConnectionTests.describe(label, cause)));
            }
        }
    }

    static Throwable unwrap(Throwable e) {
        Throwable t = e;
        while ((t instanceof ExecutionException || t instanceof CompletionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static final class StepFailure extends RuntimeException {
        final String code;

        StepFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final class Holder<T> {
        T value;
    }

    // ------------------------------------------------------------------ helpers

    public static URI parseUrl(String raw, int defaultPort) {
        String value = raw.contains("://") ? raw : "http://" + raw;
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("URL is not valid: " + raw);
        }
        if (uri.getHost() == null || uri.getScheme() == null) {
            throw new IllegalArgumentException("URL is not valid: " + raw);
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("URL must start with http:// or https://");
        }
        if (uri.getPort() < 0 && defaultPort > 0) {
            uri = URI.create(scheme + "://" + uri.getHost() + ":" + defaultPort + (uri.getRawPath() == null ? "" : uri.getRawPath()));
        }
        return uri;
    }

    public static String label(VectorDatabaseProvider provider) {
        String name = provider.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return switch (provider) {
            case PGVECTOR_BUILTIN -> "Built-in pgvector";
            case PGVECTOR -> "Postgres";
            case QDRANT -> "Qdrant";
            case PINECONE -> "Pinecone";
            case WEAVIATE -> "Weaviate";
            case MILVUS -> "Milvus";
            case CHROMA -> "Chroma";
            case ELASTICSEARCH -> "Elasticsearch";
            case OPENSEARCH -> "OpenSearch";
            case MONGODB_ATLAS -> "MongoDB Atlas";
            case AZURE_AI_SEARCH -> "Azure AI Search";
            case AZURE_COSMOS_MONGO_VCORE, AZURE_COSMOS_NOSQL -> "Azure Cosmos DB";
            case CASSANDRA -> "Cassandra";
            case ASTRA_DB -> "Astra DB";
            case COUCHBASE -> "Couchbase";
            case INFINISPAN -> "Infinispan";
            case MARIADB -> "MariaDB";
            case ORACLE -> "Oracle";
            case TABLESTORE -> "Tablestore";
            case VESPA -> "Vespa";
            case REDIS -> "Redis";
            case NEO4J -> "Neo4j";
            case CLICKHOUSE -> "ClickHouse";
            case DUCKDB -> "DuckDB";
            case COHERENCE -> "Coherence";
            default -> Character.toUpperCase(name.charAt(0)) + name.substring(1);
        };
    }
}
