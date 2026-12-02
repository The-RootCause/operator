package com.platform.sync.serialize;

import com.platform.sync.ParsedKnowledgeBase;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The serializer's output depends only on its input: no shared state between dumps, no anchors/aliases. */
class YamlSerializerDeterminismTest {

    private final YamlEntitySerializer serializer = new YamlEntitySerializer();

    /** The same list and map instances referenced from several keys: what used to produce {@code &id001}. */
    private static Map<String, Object> withSharedReferences() {
        List<String> shared = List.of("alpha", "beta");
        Map<String, Object> sharedMap = new LinkedHashMap<>();
        sharedMap.put("k", "v");
        sharedMap.put("list", shared);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("first", shared);
        doc.put("second", shared);
        doc.put("nested", Map.of("again", shared, "map", sharedMap));
        doc.put("map", sharedMap);
        return doc;
    }

    @Test
    void dumpingTwiceIsByteIdentical() {
        String first = serializer.toYaml(withSharedReferences());
        String second = serializer.toYaml(withSharedReferences());
        assertThat(second).isEqualTo(first);
    }

    @Test
    void sharedValuesAreWrittenOutWithoutAnchorsOrAliases() {
        String yaml = serializer.toYaml(withSharedReferences());
        assertThat(yaml).doesNotContain("&id").doesNotContain("*id");
        assertThat(yaml).contains("first:\n- alpha\n- beta").contains("second:\n- alpha\n- beta");
    }

    @Test
    void outputDoesNotDependOnEarlierDumps() {
        String fresh = new YamlEntitySerializer().toYaml(withSharedReferences());
        YamlEntitySerializer used = new YamlEntitySerializer();
        for (int i = 0; i < 5; i++) {
            used.toYaml(withSharedReferences());
        }
        assertThat(used.toYaml(withSharedReferences())).isEqualTo(fresh);
    }

    @Test
    void parsedEntitiesWithSharedListsDumpDeterministically() {
        List<String> sources = List.of("URL:https://docs.example.test/faq");
        Map<String, Object> chunking = Map.of("chunkSize", 800, "overlapTags", sources);
        ParsedKnowledgeBase kb = new ParsedKnowledgeBase("id-1", "knowledge/faq/kb.yaml", null, "faq", null, chunking, sources, null, Map.of(), null);
        String first = serializer.toYaml(kb);
        assertThat(serializer.toYaml(kb)).isEqualTo(first);
        assertThat(first).doesNotContain("&id").doesNotContain("*id");
    }
}
