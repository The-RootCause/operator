package com.platform.sync.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedKbSource;
import com.platform.sync.ParsedKnowledgeBase;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.platform.sync.definition.DefinitionMaps.mapValue;
import static com.platform.sync.definition.DefinitionMaps.requireId;
import static com.platform.sync.definition.DefinitionMaps.sortKeysDeep;
import static com.platform.sync.definition.DefinitionMaps.str;
import static com.platform.sync.definition.DefinitionMaps.stringList;

/** {@code knowledge/<slug>/kb.yaml}. */
public final class KnowledgeBaseDefinitionKind implements DefinitionKind {

    @Override
    public String key() {
        return "knowledgeBase";
    }

    @Override
    public String snapshotType() {
        return "KNOWLEDGE_BASE";
    }

    @Override
    public String directory() {
        return "knowledge";
    }

    @Override
    public String fileName() {
        return "kb.yaml";
    }

    @Override
    public String label() {
        return "Knowledge base";
    }

    @Override
    public String pluralLabel() {
        return "Knowledge bases";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedKnowledgeBase.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("embedding_model", "vector_database", "retrieval.reranker", "retrieval.llm_rerank_model");
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String id = requireId(raw, filePath);
        return new ParsedKnowledgeBase(id, filePath, blobSha, slugOf(filePath), str(raw.get("embedding_model")),
                mapValue(raw.get("chunking")), legacySourceStrings(raw.get("sources")), str(raw.get("vector_database")),
                mapValue(raw.get("retrieval")), structuredSources(raw.get("sources")));
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedKnowledgeBase k = (ParsedKnowledgeBase) entity;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", k.id());
        m.put("embedding_model", k.embeddingModelConfigRef());
        m.put("chunking", sortKeysDeep(k.chunkingConfig()));
        if (k.sources() != null && k.sources().isEmpty()) {
            // Declared empty: `sources: {}` (an empty LIST is the legacy "undeclared" form).
            m.put("sources", new LinkedHashMap<>());
        } else if (k.sources() != null) {
            // Structured, sorted by (type, ref) so the order never depends on row order.
            m.put("sources", k.sources().stream()
                    .sorted(Comparator.comparing(ParsedKbSource::type).thenComparing(ParsedKbSource::ref))
                    .map(ParsedKbSource::toYaml)
                    .toList());
        } else {
            m.put("sources", k.sourceUris());
        }
        // Only emitted when set, so a KB on the built-in store with default retrieval settings
        // serializes byte-identically to before these fields existed.
        if (k.vectorDatabaseRef() != null && !k.vectorDatabaseRef().isBlank()) {
            m.put("vector_database", k.vectorDatabaseRef());
        }
        if (k.retrievalConfig() != null && !k.retrievalConfig().isEmpty()) {
            m.put("retrieval", sortKeysDeep(k.retrievalConfig()));
        }
        return m;
    }

    /**
     * {@code sources:} in the structured form ({@code [{type, uri|name, sha256?}]}); {@code null}
     * (undeclared) when absent or in the legacy string form — legacy files mirrored the database at
     * write time only, so they never become authoritative for a sync. An empty list is undeclared
     * too (older files always wrote {@code sources: []}, whatever the database held later). The
     * platform writes a declared-empty set as {@code sources: {}}, which is read as "no sources".
     */
    static List<ParsedKbSource> structuredSources(Object o) {
        if (o instanceof Map<?, ?> map) {
            // `sources: {}` (what the platform writes for "no sources") is declared empty; a keyed map
            // `{<any key>: {type, uri|name, sha256?}}` is read like the list form.
            List<ParsedKbSource> out = new ArrayList<>();
            for (Object item : map.values()) {
                if (item instanceof Map<?, ?> entry) {
                    ParsedKbSource source = ParsedKbSource.fromYaml(entry);
                    if (source != null) {
                        out.add(source);
                    }
                }
            }
            return out;
        }
        if (!(o instanceof List<?> list) || list.isEmpty() || list.stream().anyMatch(item -> !(item instanceof Map<?, ?>))) {
            return null;
        }
        List<ParsedKbSource> out = new ArrayList<>();
        for (Object item : list) {
            ParsedKbSource source = ParsedKbSource.fromYaml((Map<?, ?>) item);
            if (source != null) {
                out.add(source);
            }
        }
        return out;
    }

    private static List<String> legacySourceStrings(Object o) {
        if (o instanceof List<?> list && list.stream().noneMatch(item -> item instanceof Map<?, ?>)) {
            return stringList(o);
        }
        return null;
    }
}
