package com.platform.application.connections.reranker;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wizard payload for a reranker (contract v2 §2), used for the draft test, POST and PUT.
 * {@code config} (alias {@code extra}): the provider's fields from {@code GET /rerankers/catalog/{provider}/fields}
 * — e.g. {@code baseUrl} (Cohere/Voyage/Jina), {@code url} (custom endpoint), {@code modelPath}/{@code tokenizerPath} (ONNX).
 * {@code secretValue}/{@code secretEnvironmentIds}: "paste a value" (saved as the environment secret
 * {@code credentialRef} names). Test-only: {@code question}, {@code knowledgeBaseId}.
 */
public record RerankerPayload(
        String provider,
        String name,
        String credentialRef,
        String secretValue,
        List<UUID> secretEnvironmentIds,
        String model,
        Integer candidates,
        Integer keepTop,
        Double minScore,
        Map<String, Object> config,
        /* Alias of config (the frontend wizard's name); merged into config, config wins on conflicts. */
        Map<String, Object> extra,
        List<UUID> attachKnowledgeBaseIds,
        String question,
        UUID knowledgeBaseId,
        String testRunId) {

    /** Excluded from the payload hash: they don't change the reranker that was tested. */
    public static final List<String> NOT_TESTED = List.of("name", "attachKnowledgeBaseIds", "question", "knowledgeBaseId", "testRunId", "extra");
}
