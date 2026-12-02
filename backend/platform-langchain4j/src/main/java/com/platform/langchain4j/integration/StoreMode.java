package com.platform.langchain4j.integration;

/** How an {@link EmbeddingStoreFactory}-built store will be used. */
public enum StoreMode {
    /** Retrieval: never creates or drops the collection/table. */
    READ,
    /** Ingestion: create the collection/table if missing, keep existing vectors. */
    WRITE,
    /** Ingestion after an embedding-model change: drop and recreate at the new dimension. */
    REBUILD
}
