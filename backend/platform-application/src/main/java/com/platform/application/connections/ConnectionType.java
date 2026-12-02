package com.platform.application.connections;

/**
 * The connection types of docs/integrations-contract.md v2, one wizard each. The first three are
 * Models &amp; data connections; {@code OBSERVABILITY_DESTINATION} (§6) only shares the
 * {@link TestRunRegistry} test gate.
 */
public enum ConnectionType {
    LANGUAGE_MODEL,
    RERANKER,
    VECTOR_DATABASE,
    OBSERVABILITY_DESTINATION,
    /** Functions (docs/functions.md): {@code POST .../functions/test} gates create/change. */
    FUNCTION
}
