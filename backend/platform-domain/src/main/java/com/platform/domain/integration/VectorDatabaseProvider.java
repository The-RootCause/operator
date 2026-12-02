package com.platform.domain.integration;

/**
 * Vector database providers (contract v2 §3). {@code PGVECTOR_BUILTIN} is the platform's own
 * Postgres — implicit, never a saved connection; KBs with no vector database use it. GA status and
 * display order live in platform-application's {@code ConnectionsCatalog}; each GA provider has one
 * adapter in platform-langchain4j's {@code integration.adapters} package.
 */
public enum VectorDatabaseProvider {
    PGVECTOR_BUILTIN,
    // design providers
    PINECONE,
    QDRANT,
    WEAVIATE,
    PGVECTOR,
    // extras (every vector store module in LangChain4j BOM 1.20.0, plus a few with no module yet)
    ASTRA_DB,
    AZURE_AI_SEARCH,
    AZURE_COSMOS_MONGO_VCORE,
    AZURE_COSMOS_NOSQL,
    CASSANDRA,
    CHROMA,
    CLICKHOUSE,
    COHERENCE,
    COUCHBASE,
    DUCKDB,
    ELASTICSEARCH,
    INFINISPAN,
    MARIADB,
    MILVUS,
    MONGODB_ATLAS,
    NEO4J,
    OPENSEARCH,
    ORACLE,
    REDIS,
    TABLESTORE,
    VESPA
}
