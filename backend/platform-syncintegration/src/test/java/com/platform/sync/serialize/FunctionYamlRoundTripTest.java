package com.platform.sync.serialize;

import com.platform.sync.ParsedFunction;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** functions/&lt;slug&gt;/function.yaml: path recognition, parse (folder slug wins), canonical serialization. */
class FunctionYamlRoundTripTest {

    private final YamlConfigFileParser parser = new YamlConfigFileParser();
    private final YamlEntitySerializer serializer = new YamlEntitySerializer();

    @Test
    void parsesSerializesAndRoundTrips() {
        String yaml = """
                id: 7e0a7d55-0000-4000-8000-000000000001
                slug: wrong-slug
                name: Classify outcome
                triggers:
                  - on: transcript.ended
                    when: "$count(transcript.messages) > 2"
                steps:
                  - id: shape
                    type: transform
                    expression: "{ 'turns': $count(transcript.messages) }"
                    next: done
                  - id: done
                    type: end
                """;
        assertThat(YamlConfigFileParser.isConfigFilePath("functions/classify/function.yaml")).isTrue();
        assertThat(YamlConfigFileParser.isConfigFilePath("functions/classify/other.yaml")).isFalse();

        ParsedFunction parsed = (ParsedFunction) parser.parse("functions/classify/function.yaml", yaml);
        assertThat(parsed.id()).isEqualTo("7e0a7d55-0000-4000-8000-000000000001");
        assertThat(parsed.slug()).isEqualTo("classify");
        assertThat(parsed.definition()).doesNotContainKey("id").containsEntry("slug", "classify");
        assertThat((List<?>) parsed.definition().get("steps")).hasSize(2);

        String written = serializer.toYaml(parsed);
        assertThat(written).startsWith("id: 7e0a7d55-0000-4000-8000-000000000001\nslug: classify\nname: Classify outcome\n");
        // "on" would read back as a YAML 1.1 boolean unquoted; the writer quotes it.
        assertThat(written).contains("'on': transcript.ended");
        // Step order is preserved (lists are never sorted).
        assertThat(written.indexOf("id: shape")).isLessThan(written.indexOf("id: done"));

        ParsedFunction again = (ParsedFunction) parser.parse("functions/classify/function.yaml", written);
        assertThat(again.definition()).isEqualTo(parsed.definition());
        assertThat(serializer.toYaml(again)).isEqualTo(written);
    }

    @Test
    void unknownTopLevelKeysAreKeptAfterTheKnownOnes() {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("zeta", "kept");
        def.put("steps", List.of(Map.of("id", "done", "type", "end")));
        def.put("slug", "s");
        String yaml = serializer.toYaml(new ParsedFunction("abc", "functions/s/function.yaml", null, "s", def));
        assertThat(yaml).isEqualTo("id: abc\nslug: s\nsteps:\n- id: done\n  type: end\nzeta: kept\n");
    }
}
