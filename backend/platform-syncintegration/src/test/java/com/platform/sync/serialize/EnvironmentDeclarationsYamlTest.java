package com.platform.sync.serialize;

import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedProjectSettings;
import com.platform.sync.ParsedStateVariables;
import com.platform.sync.ParsedVariableSchema;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** state/variables.yaml, variables.yaml and project.yaml: parse, canonical serialization, round trip. */
class EnvironmentDeclarationsYamlTest {

    private final YamlConfigFileParser parser = new YamlConfigFileParser();
    private final YamlEntitySerializer serializer = new YamlEntitySerializer();

    @Test
    void stateVariablesRoundTrip() {
        String yaml = """
                variables:
                  tier:
                    type: string
                    description: Customer tier
                    default: silver
                  order_id:
                    type: NUMBER
                  cart:
                    type: OBJECT
                    default: null
                """;
        ParsedStateVariables parsed = (ParsedStateVariables) parser.parse("state/variables.yaml", yaml);
        assertThat(parsed.variables()).containsOnlyKeys("tier", "order_id", "cart");
        assertThat(parsed.variables().get("tier").type()).isEqualTo("STRING");
        assertThat(parsed.variables().get("tier").defaultValue()).isEqualTo("silver");
        assertThat(parsed.variables().get("order_id").hasDefault()).isFalse();
        // An explicit null default is a declared default.
        assertThat(parsed.variables().get("cart").hasDefault()).isTrue();
        assertThat(parsed.id()).isEqualTo(DefinitionKinds.STATE_VARIABLES.documentId());

        String out = serializer.toYaml(parsed);
        assertThat(out).doesNotStartWith("id:").doesNotContain("\nid:");
        ParsedEntity again = parser.parse("state/variables.yaml", out);
        assertThat(serializer.toYaml(again)).isEqualTo(out);
        assertThat(out.indexOf("cart:")).isLessThan(out.indexOf("order_id:")); // keys sorted
    }

    @Test
    void variableSchemaNeverCarriesValues() {
        String yaml = """
                variables:
                  API_BASE_URL:
                    description: Orders API
                  API_TOKEN:
                    type: string
                    secret: true
                  RETRIES:
                    type: integer
                """;
        ParsedVariableSchema parsed = (ParsedVariableSchema) parser.parse("variables.yaml", yaml);
        assertThat(parsed.variables().get("API_BASE_URL").type()).isEqualTo("string");
        assertThat(parsed.variables().get("API_BASE_URL").secret()).isFalse();
        assertThat(parsed.variables().get("API_TOKEN").secret()).isTrue();
        // Unknown type hints fall back to string.
        assertThat(parsed.variables().get("RETRIES").type()).isEqualTo("string");

        String out = serializer.toYaml(parsed);
        assertThat(out).contains("secret: true").doesNotContain("value");
        assertThat(serializer.toYaml(parser.parse("variables.yaml", out))).isEqualTo(out);
    }

    @Test
    void projectSettingsMainAgentBySlug() {
        ParsedProjectSettings parsed = (ParsedProjectSettings) parser.parse("project.yaml", "main_agent: concierge\n");
        assertThat(parsed.mainAgent()).isEqualTo("concierge");
        assertThat(serializer.toYaml(parsed)).isEqualTo("main_agent: concierge\n");
        assertThat(((ParsedProjectSettings) parser.parse("project.yaml", "main_agent: ''\n")).mainAgent()).isNull();
    }

    @Test
    void singletonPathsAreRecognised() {
        assertThat(YamlConfigFileParser.isConfigFilePath("variables.yaml")).isTrue();
        assertThat(YamlConfigFileParser.isConfigFilePath("state/variables.yaml")).isTrue();
        assertThat(YamlConfigFileParser.isConfigFilePath("project.yaml")).isTrue();
        assertThat(YamlConfigFileParser.isConfigFilePath("agents/variables.yaml")).isFalse();
        assertThat(YamlConfigFileParser.isConfigFilePath("state/other.yaml")).isFalse();
    }
}
