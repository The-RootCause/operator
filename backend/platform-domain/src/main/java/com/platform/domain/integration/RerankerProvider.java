package com.platform.domain.integration;

/** Reranker providers (contract v2 §2). GA status/order: platform-application's {@code ConnectionsCatalog}. */
public enum RerankerProvider {
    COHERE,
    VOYAGE,
    JINA,
    /** Any HTTP scoring API: POST {query, documents[]} → {scores[]} (see CustomHttpScoringModel). */
    CUSTOM_HTTP,
    ONNX_LOCAL,
    VERTEX_AI,
    WATSONX,
    XINFERENCE
}
