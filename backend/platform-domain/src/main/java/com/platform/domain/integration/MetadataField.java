package com.platform.domain.integration;

/**
 * A declared metadata field of a vector database index. {@code filterable} fields get a payload
 * index where the provider supports one (Qdrant) and are what the round-trip test's FILTER step uses.
 * {@code type}: TEXT | KEYWORD | DATE | NUMBER | BOOLEAN.
 */
public record MetadataField(String name, String type, boolean filterable) {
}
