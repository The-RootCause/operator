package com.platform.sync.serialize;

import com.platform.sync.ParsedKnowledgeBase;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** kb.yaml carries {@code vector_database: <slug>} + a {@code retrieval:} block, and stays byte-identical when they're unset. */
class KnowledgeBaseYamlRoundTripTest {

    private final YamlEntitySerializer serializer = new YamlEntitySerializer();
    private final YamlConfigFileParser parser = new YamlConfigFileParser();

    @Test
    void vectorDatabaseAndRetrieval_roundTrip() {
        ParsedKnowledgeBase kb = new ParsedKnowledgeBase("7f1c0000-0000-0000-0000-000000000001", "knowledge/help-center/kb.yaml",
                null, "help-center", "3a1c0000-0000-0000-0000-000000000009", Map.of("chunkSize", 800), List.of("URL:https://acme.test/faq"),
                "qdrant", Map.of("top_k", 6, "min_score", 0.5, "reranker", "cohere-rerank", "rerank_candidates", 30, "rerank_keep_top", 4), null);
        String yaml = serializer.toYaml(kb);
        System.out.println("KB_YAML_BEGIN\n" + yaml + "KB_YAML_END");
        assertThat(yaml).contains("vector_database: qdrant").contains("reranker: cohere-rerank").contains("rerank_keep_top: 4");
        ParsedKnowledgeBase back = (ParsedKnowledgeBase) parser.parse("knowledge/help-center/kb.yaml", yaml);
        assertThat(back.vectorDatabaseRef()).isEqualTo("qdrant");
        assertThat(back.retrievalConfig()).isEqualTo(kb.retrievalConfig());
        assertThat(back.chunkingConfig()).isEqualTo(Map.of("chunkSize", 800));
    }

    @Test
    void unsetFields_serializeExactlyAsBefore() {
        ParsedKnowledgeBase legacy = new ParsedKnowledgeBase("id-1", "knowledge/faq/kb.yaml", null, "faq", null, Map.of(), List.of(), null, Map.of(), null);
        String yaml = serializer.toYaml(legacy);
        assertThat(yaml).doesNotContain("vector_database").doesNotContain("retrieval");
        assertThat(yaml.lines().filter(l -> !l.startsWith(" ") && !l.startsWith("-")).map(l -> l.split(":")[0]).toList())
                .containsExactly("id", "embedding_model", "chunking", "sources");
    }

    @Test
    void structuredSources_roundTripSortedAndLossless() {
        List<com.platform.sync.ParsedKbSource> sources = List.of(
                new com.platform.sync.ParsedKbSource("url", "https://docs.example.test/faq", null),
                new com.platform.sync.ParsedKbSource("upload", "3f2a-handbook.pdf", "ab12"),
                new com.platform.sync.ParsedKbSource("git_file", "docs/policies.md", null));
        ParsedKnowledgeBase kb = new ParsedKnowledgeBase("id-1", "knowledge/faq/kb.yaml", null, "faq", "embed-small",
                Map.of(), null, null, Map.of(), sources);

        String yaml = serializer.toYaml(kb);
        assertThat(yaml).contains("type: upload").contains("name: 3f2a-handbook.pdf").contains("sha256: ab12")
                .contains("uri: docs/policies.md").doesNotContain("/data/");
        ParsedKnowledgeBase back = (ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml", yaml);
        assertThat(back.sources()).containsExactly(
                new com.platform.sync.ParsedKbSource("git_file", "docs/policies.md", null),
                new com.platform.sync.ParsedKbSource("upload", "3f2a-handbook.pdf", "ab12"),
                new com.platform.sync.ParsedKbSource("url", "https://docs.example.test/faq", null));
        assertThat(back.embeddingModelConfigRef()).isEqualTo("embed-small");
        assertThat(back.sourceUris()).contains("UPLOADED_OBJECT:3f2a-handbook.pdf");
        assertThat(serializer.toYaml(back)).isEqualTo(yaml);
    }

    @Test
    void legacyAndEmptySourceLists_areUndeclared() {
        ParsedKnowledgeBase legacy = (ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml",
                "id: id-1\nsources: ['URL:https://docs.example.test/faq']\n");
        assertThat(legacy.sources()).isNull();
        assertThat(legacy.sourceUris()).containsExactly("URL:https://docs.example.test/faq");
        ParsedKnowledgeBase empty = (ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml", "id: id-1\nsources: []\n");
        assertThat(empty.sources()).isNull();
    }

    /** `sources: {}` is the platform's declared-empty form: a sync removes every source (unlike the legacy `[]`). */
    @Test
    void anEmptySourceMapIsDeclaredEmptyAndRoundTrips() {
        ParsedKnowledgeBase none = (ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml", "id: id-1\nsources: {}\n");
        assertThat(none.sources()).isNotNull().isEmpty();
        String yaml = serializer.toYaml(none);
        assertThat(yaml).as("declared-empty sources stay on one line").contains("\nsources: {}\n")
                .doesNotContain("sources: []").doesNotContain("{ }");
        assertThat(((ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml", yaml)).sources()).isNotNull().isEmpty();
        // A keyed map of entries reads like the list form.
        ParsedKnowledgeBase keyed = (ParsedKnowledgeBase) parser.parse("knowledge/faq/kb.yaml",
                "id: id-1\nsources:\n  'url:https://docs.example.test/a': {type: url, uri: 'https://docs.example.test/a'}\n");
        assertThat(keyed.sources()).extracting(com.platform.sync.ParsedKbSource::ref).containsExactly("https://docs.example.test/a");
    }
}
