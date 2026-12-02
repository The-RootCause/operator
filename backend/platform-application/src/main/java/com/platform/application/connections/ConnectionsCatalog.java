package com.platform.application.connections;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Static provider catalog of the "Models & data" page (contract v2 §0). Per type: the
 * design's providers first, in the design's order, then every extra provider alphabetically by name.
 * {@code status}: GA when an implementation exists in this build (an adapter over a LangChain4j module
 * in BOM 1.20.0); COMING_SOON only when there is genuinely no module yet (greyed out in the UI).
 */
@Component
public class ConnectionsCatalog {

    public enum Status { GA, COMING_SOON }

    public record Entry(ConnectionType type, String provider, String name, String tagline, Status status, String docsUrl) {
    }

    private static final List<Entry> ENTRIES = build();

    private static List<Entry> build() {
        List<Entry> out = new ArrayList<>();
        // Language models (owned by the language-model connection work; statuses per contract §5)
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "OPENAI", "OpenAI", "Chat, reasoning, embeddings", Status.GA,
                "https://platform.openai.com/docs/models"));
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "ANTHROPIC", "Anthropic", "Chat and tool use", Status.GA,
                "https://docs.anthropic.com/en/docs/about-claude/models"));
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "AZURE_OPENAI", "Azure OpenAI", "Your own Azure deployments", Status.GA,
                "https://learn.microsoft.com/azure/ai-services/openai/"));
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "BEDROCK", "Amazon Bedrock", "Models in your AWS account", Status.GA,
                "https://docs.aws.amazon.com/bedrock/"));
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "VERTEX_AI", "Google Vertex AI", "Models in your GCP project", Status.GA,
                "https://cloud.google.com/vertex-ai/generative-ai/docs"));
        out.add(new Entry(ConnectionType.LANGUAGE_MODEL, "OPENAI_COMPATIBLE", "OpenAI-compatible", "Self-hosted or proxy endpoint", Status.GA,
                "https://platform.openai.com/docs/api-reference/chat"));
        // Language models beyond the design's six, alphabetically (language-model connection work;
        // implementations in com.platform.application.modelconnection.LanguageModelProviders).
        // DeepSeek / Fireworks / GitHub Models / Groq / OpenRouter / Together are OpenAI-compatible presets.
        out.addAll(sorted(List.of(
                new Entry(ConnectionType.LANGUAGE_MODEL, "DEEPSEEK", "DeepSeek", "Reasoning models, low cost", Status.GA,
                        "https://api-docs.deepseek.com/"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "FIREWORKS", "Fireworks AI", "Fast open-model inference", Status.GA,
                        "https://docs.fireworks.ai/"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "GITHUB_MODELS", "GitHub Models", "Models with a GitHub token", Status.GA,
                        "https://docs.github.com/en/github-models"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "GOOGLE_AI_GEMINI", "Google AI Gemini", "Gemini with an API key", Status.GA,
                        "https://ai.google.dev/gemini-api/docs"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "GROQ", "Groq", "Very fast open models", Status.GA,
                        "https://console.groq.com/docs"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "HUGGING_FACE", "Hugging Face", "Open models, hosted inference", Status.GA,
                        "https://huggingface.co/docs/inference-providers"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "WATSONX", "IBM watsonx", "Models in IBM Cloud", Status.GA,
                        "https://www.ibm.com/docs/en/watsonx/saas"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "MISTRAL_AI", "Mistral AI", "Chat, code, embeddings", Status.GA,
                        "https://docs.mistral.ai/"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "OLLAMA", "Ollama", "Local open-weight models", Status.GA,
                        "https://github.com/ollama/ollama/blob/main/docs/openai.md"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "OPENROUTER", "OpenRouter", "Many models, one key", Status.GA,
                        "https://openrouter.ai/docs"),
                new Entry(ConnectionType.LANGUAGE_MODEL, "TOGETHER", "Together AI", "Open models, hosted", Status.GA,
                        "https://docs.together.ai/"))));

        // Rerankers: design order, then extras alphabetically
        out.add(new Entry(ConnectionType.RERANKER, "COHERE", "Cohere Rerank", "Multilingual reranking", Status.GA,
                "https://docs.cohere.com/docs/rerank"));
        out.add(new Entry(ConnectionType.RERANKER, "VOYAGE", "Voyage AI", "Domain-tuned rerankers", Status.GA,
                "https://docs.voyageai.com/docs/reranker"));
        out.add(new Entry(ConnectionType.RERANKER, "JINA", "Jina", "Open-weight rerankers", Status.GA,
                "https://jina.ai/reranker/"));
        out.add(new Entry(ConnectionType.RERANKER, "CUSTOM_HTTP", "Custom endpoint", "Any scoring API over HTTP", Status.GA, null));
        out.addAll(sorted(List.of(
                new Entry(ConnectionType.RERANKER, "WATSONX", "IBM watsonx.ai", "Rerank in IBM Cloud", Status.GA,
                        "https://www.ibm.com/docs/en/watsonx/saas?topic=solutions-reranking-document-passages"),
                new Entry(ConnectionType.RERANKER, "ONNX_LOCAL", "Local cross-encoder", "Runs inside the platform", Status.GA,
                        "https://docs.langchain4j.dev/integrations/scoring-reranking-models/in-process"),
                new Entry(ConnectionType.RERANKER, "VERTEX_AI", "Vertex AI Ranking", "Google semantic ranker", Status.GA,
                        "https://cloud.google.com/generative-ai-app-builder/docs/ranking"),
                new Entry(ConnectionType.RERANKER, "XINFERENCE", "Xinference", "Self-hosted rerank models", Status.COMING_SOON,
                        "https://inference.readthedocs.io/"))));

        // Vector databases: design order, then extras alphabetically
        out.add(new Entry(ConnectionType.VECTOR_DATABASE, "PINECONE", "Pinecone", "Serverless", Status.GA, "https://docs.pinecone.io/"));
        out.add(new Entry(ConnectionType.VECTOR_DATABASE, "QDRANT", "Qdrant", "Cloud or self-hosted", Status.GA, "https://qdrant.tech/documentation/"));
        out.add(new Entry(ConnectionType.VECTOR_DATABASE, "WEAVIATE", "Weaviate", "Hybrid keyword + vector", Status.GA,
                "https://weaviate.io/developers/weaviate"));
        out.add(new Entry(ConnectionType.VECTOR_DATABASE, "PGVECTOR", "Postgres pgvector", "Your existing database", Status.GA,
                "https://github.com/pgvector/pgvector"));
        out.addAll(sorted(List.of(
                new Entry(ConnectionType.VECTOR_DATABASE, "CASSANDRA", "Apache Cassandra", "Vector search on Cassandra 5", Status.GA,
                        "https://cassandra.apache.org/doc/latest/cassandra/developing/cql/indexing/sai/vector-search/overview.html"),
                new Entry(ConnectionType.VECTOR_DATABASE, "ASTRA_DB", "Astra DB", "Serverless Cassandra by DataStax", Status.GA,
                        "https://docs.datastax.com/en/astra-db-serverless/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "AZURE_AI_SEARCH", "Azure AI Search", "Vector search in Azure", Status.GA,
                        "https://learn.microsoft.com/azure/search/vector-search-overview"),
                new Entry(ConnectionType.VECTOR_DATABASE, "AZURE_COSMOS_MONGO_VCORE", "Azure Cosmos DB for MongoDB", "MongoDB vCore vectors", Status.GA,
                        "https://learn.microsoft.com/azure/cosmos-db/mongodb/vcore/vector-search"),
                new Entry(ConnectionType.VECTOR_DATABASE, "AZURE_COSMOS_NOSQL", "Azure Cosmos DB for NoSQL", "Vectors next to your data", Status.GA,
                        "https://learn.microsoft.com/azure/cosmos-db/nosql/vector-search"),
                new Entry(ConnectionType.VECTOR_DATABASE, "CHROMA", "Chroma", "Open-source embedding store", Status.GA,
                        "https://docs.trychroma.com/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "CLICKHOUSE", "ClickHouse", "Vectors in your analytics DB", Status.COMING_SOON,
                        "https://clickhouse.com/docs/engines/table-engines/mergetree-family/annindexes"),
                new Entry(ConnectionType.VECTOR_DATABASE, "COHERENCE", "Oracle Coherence", "In-memory data grid", Status.COMING_SOON,
                        "https://coherence.community/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "COUCHBASE", "Couchbase", "Vector search on Capella", Status.GA,
                        "https://docs.couchbase.com/server/current/vector-search/vector-search.html"),
                new Entry(ConnectionType.VECTOR_DATABASE, "DUCKDB", "DuckDB", "Embedded analytics + vectors", Status.COMING_SOON,
                        "https://duckdb.org/docs/extensions/vss"),
                new Entry(ConnectionType.VECTOR_DATABASE, "ELASTICSEARCH", "Elasticsearch", "Keyword + kNN search", Status.GA,
                        "https://www.elastic.co/guide/en/elasticsearch/reference/current/knn-search.html"),
                new Entry(ConnectionType.VECTOR_DATABASE, "INFINISPAN", "Infinispan", "In-memory vector cache", Status.GA,
                        "https://infinispan.org/docs/stable/titles/query/query.html#vector-search"),
                new Entry(ConnectionType.VECTOR_DATABASE, "MARIADB", "MariaDB", "Vectors in MariaDB 11.7+", Status.GA,
                        "https://mariadb.com/kb/en/vectors/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "MILVUS", "Milvus", "Open-source, also Zilliz Cloud", Status.GA,
                        "https://milvus.io/docs"),
                new Entry(ConnectionType.VECTOR_DATABASE, "MONGODB_ATLAS", "MongoDB Atlas", "Atlas Vector Search", Status.GA,
                        "https://www.mongodb.com/docs/atlas/atlas-vector-search/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "NEO4J", "Neo4j", "Vectors on your graph", Status.COMING_SOON,
                        "https://neo4j.com/docs/cypher-manual/current/indexes/semantic-indexes/vector-indexes/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "OPENSEARCH", "OpenSearch", "Self-hosted or AWS k-NN", Status.GA,
                        "https://opensearch.org/docs/latest/search-plugins/knn/index/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "ORACLE", "Oracle Database", "AI Vector Search in 23ai", Status.GA,
                        "https://docs.oracle.com/en/database/oracle/oracle-database/23/vecse/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "REDIS", "Redis", "In-memory vector search", Status.COMING_SOON,
                        "https://redis.io/docs/latest/develop/interact/search-and-query/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "TABLESTORE", "Tablestore", "Alibaba Cloud vectors", Status.GA,
                        "https://www.alibabacloud.com/help/en/tablestore/"),
                new Entry(ConnectionType.VECTOR_DATABASE, "VESPA", "Vespa", "Big-data serving engine", Status.GA,
                        "https://docs.vespa.ai/"))));
        return List.copyOf(out);
    }

    private static List<Entry> sorted(List<Entry> entries) {
        return entries.stream().sorted(Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT))).toList();
    }

    public List<Entry> entries() {
        return ENTRIES;
    }

    public Optional<Entry> find(ConnectionType type, String provider) {
        return ENTRIES.stream().filter(e -> e.type() == type && e.provider().equals(provider)).findFirst();
    }

    /** 400 unless {@code provider} is a GA catalog entry of {@code type}. */
    public Entry requireAvailable(ConnectionType type, String provider) {
        Entry entry = find(type, provider)
                .orElseThrow(() -> new IllegalArgumentException("Unknown " + type + " provider: " + provider));
        if (entry.status() != Status.GA) {
            throw new IllegalArgumentException(entry.name() + " is coming soon and can't be connected yet");
        }
        return entry;
    }
}
