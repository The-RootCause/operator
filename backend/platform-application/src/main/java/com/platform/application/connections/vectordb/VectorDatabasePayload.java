package com.platform.application.connections.vectordb;

import com.platform.domain.integration.MetadataField;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wizard payload for a vector database (contract v2 §3), used for the draft test, POST and PUT.
 * {@code secretValue} + {@code secretEnvironmentIds} are the "paste a value" variant of the
 * Credentials step: on save the value is stored as the environment secret {@code credentialRef}
 * names, in those environments (all when empty) — never on the connection, never echoed back.
 * {@code skippedEnvironments} accepts environment ids or names. {@code environmentIds} (test only)
 * retries a subset of environments.
 */
public record VectorDatabasePayload(
        String provider,
        String name,
        Map<String, Object> connection,
        String credentialRef,
        String secretValue,
        List<UUID> secretEnvironmentIds,
        Index index,
        UseInKnowledge useInKnowledge,
        List<String> skippedEnvironments,
        List<UUID> environmentIds,
        String testRunId) {

    /** {@code mode}: CREATE | EXISTING. {@code similarity}: COSINE | DOT_PRODUCT | EUCLIDEAN. */
    public record Index(String mode, String collectionName, UUID embeddingModelConfigId, Integer dimensions, String similarity,
                        Boolean separatePerEnvironment, List<MetadataField> metadataFields) {
    }

    /** {@code mode}: MOVE (repoint these KBs + mark for reindex) | START_FRESH (nothing). */
    public record UseInKnowledge(String mode, List<UUID> knowledgeBaseIds) {
    }

    /** Fields that don't change what the round-trip test exercised (excluded from the payload hash). */
    public static final List<String> NOT_TESTED = List.of("name", "useInKnowledge", "skippedEnvironments", "environmentIds", "testRunId");
}
