package com.platform.langchain4j.integration;

import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.adapters.AstraDbAdapter;
import com.platform.langchain4j.integration.adapters.AzureAiSearchAdapter;
import com.platform.langchain4j.integration.adapters.AzureCosmosMongoVCoreAdapter;
import com.platform.langchain4j.integration.adapters.AzureCosmosNoSqlAdapter;
import com.platform.langchain4j.integration.adapters.CassandraAdapter;
import com.platform.langchain4j.integration.adapters.ChromaAdapter;
import com.platform.langchain4j.integration.adapters.CouchbaseAdapter;
import com.platform.langchain4j.integration.adapters.ElasticsearchAdapter;
import com.platform.langchain4j.integration.adapters.InfinispanAdapter;
import com.platform.langchain4j.integration.adapters.MariaDbAdapter;
import com.platform.langchain4j.integration.adapters.MilvusAdapter;
import com.platform.langchain4j.integration.adapters.MongoDbAtlasAdapter;
import com.platform.langchain4j.integration.adapters.OpenSearchAdapter;
import com.platform.langchain4j.integration.adapters.OracleAdapter;
import com.platform.langchain4j.integration.adapters.PgVectorAdapter;
import com.platform.langchain4j.integration.adapters.PineconeAdapter;
import com.platform.langchain4j.integration.adapters.QdrantAdapter;
import com.platform.langchain4j.integration.adapters.TablestoreAdapter;
import com.platform.langchain4j.integration.adapters.VectorStoreAdapter;
import com.platform.langchain4j.integration.adapters.VespaAdapter;
import com.platform.langchain4j.integration.adapters.WeaviateAdapter;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactoryImpl;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-server verification of the generic vector database runtime: Qdrant, Weaviate, Chroma and
 * external pgvector in Testcontainers run the full contract v2 round trip (reach, create, write,
 * search, filter, delete) plus the exact ingestion/retrieval/reranking path the platform uses
 * (deterministic {@link ProbeEmbeddingModel}, so no embedding provider is needed). Every other adapter
 * is driven against an unreachable endpoint / fake credential and must fail cleanly within the 10s
 * per-step budget.
 */
@Testcontainers
class EmbeddingStoreFactoryIT {

    @Container
    static final GenericContainer<?> QDRANT = new GenericContainer<>("qdrant/qdrant:v1.17.1")
            .withExposedPorts(6333, 6334)
            .waitingFor(Wait.forHttp("/readyz").forPort(6333));

    @Container
    static final GenericContainer<?> WEAVIATE = new GenericContainer<>("semitechnologies/weaviate:1.32.0")
            .withEnv("AUTHENTICATION_ANONYMOUS_ACCESS_ENABLED", "true")
            .withEnv("DEFAULT_VECTORIZER_MODULE", "none")
            .withEnv("PERSISTENCE_DATA_PATH", "/var/lib/weaviate")
            .withEnv("CLUSTER_HOSTNAME", "node1")
            .withExposedPorts(8080, 50051)
            .waitingFor(Wait.forHttp("/v1/.well-known/ready").forPort(8080));

    @Container
    static final GenericContainer<?> CHROMA = new GenericContainer<>("chromadb/chroma:1.5.9")
            .withExposedPorts(8000)
            .waitingFor(Wait.forHttp("/api/v2/heartbeat").forPort(8000));

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    private static final List<VectorStoreAdapter> ALL_ADAPTERS = List.of(
            new QdrantAdapter(), new PgVectorAdapter(), new PineconeAdapter(), new WeaviateAdapter(), new MilvusAdapter(),
            new ChromaAdapter(), new ElasticsearchAdapter(), new OpenSearchAdapter(), new MongoDbAtlasAdapter(),
            new AzureAiSearchAdapter(), new AzureCosmosMongoVCoreAdapter(), new AzureCosmosNoSqlAdapter(), new CassandraAdapter(),
            new AstraDbAdapter(), new CouchbaseAdapter(), new InfinispanAdapter(), new MariaDbAdapter(), new OracleAdapter(),
            new TablestoreAdapter(), new VespaAdapter());

    private final EmbeddingStoreFactoryImpl factory = new EmbeddingStoreFactoryImpl(platformDataSource(), ALL_ADAPTERS);

    private static javax.sql.DataSource platformDataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        return ds;
    }

    private static VectorDatabaseSpec spec(VectorDatabaseProvider provider, Map<String, Object> connection, String credential,
                                           Similarity similarity, List<MetadataField> fields) {
        return new VectorDatabaseSpec(UUID.randomUUID(), Instant.now(), provider, connection, credential, similarity, fields);
    }

    private static VectorDatabaseSpec qdrant(String url, String key) {
        return spec(VectorDatabaseProvider.QDRANT, Map.of("url", url), key, Similarity.DOT_PRODUCT,
                List.of(new MetadataField("locale", "KEYWORD", true)));
    }

    private static String qdrantUrl() {
        return "http://" + QDRANT.getHost() + ":" + QDRANT.getMappedPort(6334);
    }

    private static VectorDatabaseSpec weaviate() {
        return spec(VectorDatabaseProvider.WEAVIATE, Map.of("url", "http://" + WEAVIATE.getHost() + ":" + WEAVIATE.getMappedPort(8080)),
                null, Similarity.COSINE, List.of(new MetadataField("locale", "KEYWORD", true)));
    }

    private static VectorDatabaseSpec chroma() {
        return spec(VectorDatabaseProvider.CHROMA, Map.of("url", "http://" + CHROMA.getHost() + ":" + CHROMA.getMappedPort(8000)),
                null, Similarity.COSINE, List.of());
    }

    private static VectorDatabaseSpec pgvector(String password) {
        return spec(VectorDatabaseProvider.PGVECTOR, Map.of("jdbcUrl", PG.getJdbcUrl(), "schema", "public", "user", PG.getUsername()),
                password, Similarity.COSINE, List.of(new MetadataField("locale", "KEYWORD", true)));
    }

    private RoundTripResult roundTrip(VectorDatabaseSpec spec, String base, boolean create) {
        String collection = factory.normalizeCollection(spec.provider(), base);
        return factory.roundTrip(spec, collection, 64, create,
                spec.metadataFields().stream().filter(MetadataField::filterable).findFirst().orElse(null));
    }

    @Test
    void roundTrip_passesOnRealServers() {
        for (VectorDatabaseSpec spec : List.of(qdrant(qdrantUrl(), null), weaviate(), chroma(), pgvector(PG.getPassword()))) {
            RoundTripResult result = roundTrip(spec, "it-help-center__main", true);
            assertThat(result.passed()).as(spec.provider() + " " + result.steps()).isTrue();
            assertThat(result.steps()).extracting(RoundTripResult.Step::key)
                    .containsExactly("REACH", "CREATE_COLLECTION", "WRITE_SAMPLES", "SEARCH", "FILTER", "DELETE_SAMPLES");
            assertThat(result.sampleSearch().get(0).expected()).isTrue();
        }
    }

    @Test
    void roundTrip_cleanFailuresWithSkippedSteps() {
        RoundTripResult refused = roundTrip(qdrant("http://127.0.0.1:1", null), "x", true);
        assertThat(refused.passed()).isFalse();
        assertThat(refused.steps().get(0).code()).isEqualTo("unreachable");
        assertThat(refused.steps().subList(1, 6)).allMatch(s -> s.status() == RoundTripResult.Status.SKIPPED);

        RoundTripResult missing = roundTrip(qdrant(qdrantUrl(), null), "does-not-exist-" + UUID.randomUUID(), false);
        assertThat(missing.steps().get(1).key()).isEqualTo("CHECK_COLLECTION");
        assertThat(missing.steps().get(1).code()).isEqualTo("missing");

        RoundTripResult badPassword = roundTrip(pgvector("wrong"), "x", true);
        assertThat(badPassword.steps().get(0).code()).isEqualTo("auth");
        assertThat(badPassword.steps().get(0).message()).isEqualTo("Authentication failed — check the user and password");
    }

    /** Every adapter without a local server must fail cleanly (a clear message, the rest SKIPPED) within the time budget. */
    @Test
    void everyOtherAdapter_failsCleanlyWithinTimeBudget() {
        Map<VectorDatabaseProvider, Map<String, Object>> unreachable = new LinkedHashMap<>();
        unreachable.put(VectorDatabaseProvider.PINECONE, Map.of("cloud", "AWS", "region", "us-east-1"));
        unreachable.put(VectorDatabaseProvider.MILVUS, Map.of("uri", "http://127.0.0.1:1"));
        unreachable.put(VectorDatabaseProvider.ELASTICSEARCH, Map.of("serverUrl", "http://127.0.0.1:1"));
        unreachable.put(VectorDatabaseProvider.OPENSEARCH, Map.of("serverUrl", "http://127.0.0.1:1"));
        unreachable.put(VectorDatabaseProvider.MONGODB_ATLAS, Map.of("databaseName", "x"));
        unreachable.put(VectorDatabaseProvider.AZURE_AI_SEARCH, Map.of("endpoint", "http://127.0.0.1:1"));
        unreachable.put(VectorDatabaseProvider.AZURE_COSMOS_MONGO_VCORE, Map.of("databaseName", "x"));
        unreachable.put(VectorDatabaseProvider.AZURE_COSMOS_NOSQL, Map.of("endpoint", "http://127.0.0.1:1", "databaseName", "x"));
        unreachable.put(VectorDatabaseProvider.CASSANDRA, Map.of("contactPoints", "127.0.0.1", "port", 1, "keyspace", "x"));
        unreachable.put(VectorDatabaseProvider.ASTRA_DB, Map.of("databaseId", UUID.randomUUID().toString(), "databaseRegion", "us-east1"));
        unreachable.put(VectorDatabaseProvider.COUCHBASE, Map.of("clusterUrl", "couchbase://127.0.0.1:1", "username", "u", "bucketName", "b"));
        unreachable.put(VectorDatabaseProvider.INFINISPAN, Map.of("host", "127.0.0.1", "port", 1));
        unreachable.put(VectorDatabaseProvider.MARIADB, Map.of("jdbcUrl", "jdbc:mariadb://127.0.0.1:1/x", "user", "u"));
        unreachable.put(VectorDatabaseProvider.ORACLE, Map.of("jdbcUrl", "jdbc:oracle:thin:@127.0.0.1:1/x", "user", "u"));
        unreachable.put(VectorDatabaseProvider.TABLESTORE, Map.of("endpoint", "http://127.0.0.1:1", "instanceName", "i", "accessKeyId", "k"));
        unreachable.put(VectorDatabaseProvider.VESPA, Map.of("url", "http://127.0.0.1:1"));
        Map<VectorDatabaseProvider, String> credentials = Map.of(
                VectorDatabaseProvider.PINECONE, "pcsk_fake_key",
                VectorDatabaseProvider.MONGODB_ATLAS, "mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=2000",
                VectorDatabaseProvider.AZURE_COSMOS_MONGO_VCORE, "mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=2000",
                VectorDatabaseProvider.AZURE_AI_SEARCH, "fake",
                VectorDatabaseProvider.AZURE_COSMOS_NOSQL, "ZmFrZQ==",
                VectorDatabaseProvider.ASTRA_DB, "AstraCS:fake",
                VectorDatabaseProvider.TABLESTORE, "fake");
        for (var e : unreachable.entrySet()) {
            long start = System.nanoTime();
            VectorDatabaseSpec spec = spec(e.getKey(), e.getValue(), credentials.get(e.getKey()), Similarity.COSINE, List.of());
            RoundTripResult result = roundTrip(spec, "it-clean-failure", true);
            long seconds = (System.nanoTime() - start) / 1_000_000_000;
            RoundTripResult.Step failure = result.firstFailure().orElse(null);
            System.out.printf("%-26s %-18s %-12s %3ds  %s%n", e.getKey(), failure == null ? "-" : failure.key(),
                    failure == null ? "-" : failure.code(), seconds, failure == null ? "PASSED?" : failure.message());
            assertThat(result.passed()).as(e.getKey().name()).isFalse();
            assertThat(failure.message()).as(e.getKey().name()).isNotBlank();
            assertThat(seconds).as(e.getKey() + " time").isLessThanOrEqualTo(22);
        }
    }

    @Test
    void ingestRetrieveRerank_onQdrantWithKbScoping() {
        VectorDatabaseSpec spec = qdrant(qdrantUrl(), null);
        String collection = "it_shared";
        ProbeEmbeddingModel embeddings = new ProbeEmbeddingModel(64);
        EmbeddingStore<TextSegment> write = factory.create(spec, collection, 64, StoreMode.WRITE);
        String kbA = UUID.randomUUID().toString();
        String kbB = UUID.randomUUID().toString();
        List<TextSegment> segments = List.of(
                segment("To reset your password open Settings and click reset password.", "s1", kbA),
                segment("Our office is closed on public holidays.", "s1", kbA),
                segment("Reset password instructions for the other knowledge base.", "s9", kbB));
        write.addAll(embeddings.embedAll(segments).content(), segments);

        EmbeddingStore<TextSegment> read = factory.create(spec, collection, 64, StoreMode.READ);
        KnowledgeRetrieverFactoryImpl retrievers = new KnowledgeRetrieverFactoryImpl();
        RetrievalSettings settings = new RetrievalSettings(5, 0.0, UUID.randomUUID(), 10, 1, null, RetrievalSettings.MODE_VECTOR, null, null, null, RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        var kbFilter = MetadataFilterBuilder.metadataKey("knowledgeBaseId").isEqualTo(kbA);

        List<Content> plain = retrievers.retrieverFor("kb", read, embeddings, settings, null, kbFilter).retrieve(Query.from("reset password"));
        assertThat(plain).hasSize(2).allMatch(c -> kbA.equals(c.textSegment().metadata().getString("knowledgeBaseId")));

        ScoringModel scorer = (List<TextSegment> segs, String q) -> Response.from(
                segs.stream().map(s -> s.text().contains("holidays") ? 0.9 : 0.1).toList());
        List<Content> reranked = retrievers.retrieverFor("kb", read, embeddings, settings, scorer, kbFilter).retrieve(Query.from("reset password"));
        assertThat(reranked).hasSize(1);
        assertThat(reranked.get(0).textSegment().text()).contains("holidays");
        assertThat(reranked.get(0).metadata()).containsKey(ContentMetadata.RERANKED_SCORE);
    }

    private static TextSegment segment(String text, String sourceId, String kbId) {
        return TextSegment.from(text, new Metadata().put("sourceId", sourceId).put("sourceUri", "test://" + sourceId).put("knowledgeBaseId", kbId));
    }
}
