package com.platform.sync.serialize;

import com.platform.sync.ParsedSkill;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** skills/<slug>/SKILL.md + references/*.md parse and serialize losslessly (docs/skills.md). */
class SkillMarkdownRoundTripTest {

    private static final String PATH = "skills/refund-policy/SKILL.md";
    private static final String SKILL_MD = """
            ---
            id: 5b0f0000-0000-0000-0000-000000000001
            name: Refund policy
            description: How to answer refund questions. Use when the caller asks for money back.
            allowed-tools: lookup-order issue-refund
            license: internal
            metadata:
              owner: support
            ---
            # Refunds

            Greet with {{caller_name}} literally — this is a template example, not a variable.

            1. Look up the order.
            2. Check the window.
            """;

    private final YamlConfigFileParser parser = new YamlConfigFileParser();
    private final YamlEntitySerializer serializer = new YamlEntitySerializer();

    @Test
    void parsesFrontmatterBodyAndReferences() {
        ParsedSkill skill = (ParsedSkill) parser.parse(PATH, SKILL_MD,
                Map.of("skills/refund-policy/references/windows.md", "# Windows\n30 days.\n",
                        "skills/other/references/x.md", "not mine"));

        assertThat(skill.slug()).isEqualTo("refund-policy");
        assertThat(skill.id()).isEqualTo("5b0f0000-0000-0000-0000-000000000001");
        assertThat(skill.name()).isEqualTo("Refund policy");
        assertThat(skill.allowedTools()).containsExactly("lookup-order", "issue-refund");
        assertThat(skill.frontmatter()).containsOnlyKeys("license", "metadata");
        assertThat(skill.body()).startsWith("# Refunds\n").contains("{{caller_name}}").endsWith("2. Check the window.\n");
        assertThat(skill.references()).containsExactly(Map.entry("windows.md", "# Windows\n30 days.\n"));
    }

    @Test
    void serializesBackToTheSameFiles() {
        ParsedSkill skill = (ParsedSkill) parser.parse(PATH, SKILL_MD, Map.of("skills/refund-policy/references/windows.md", "30 days.\n"));

        Map<String, String> files = serializer.toFiles(skill);
        assertThat(files.keySet()).containsExactly(PATH, "skills/refund-policy/references/windows.md");
        String rendered = files.get(PATH);
        assertThat(rendered).startsWith("---\nid: 5b0f0000-0000-0000-0000-000000000001\nname: Refund policy\n");
        assertThat(rendered).contains("allowed-tools: lookup-order issue-refund").contains("license: internal");
        assertThat(rendered).endsWith(skill.body());

        ParsedSkill back = (ParsedSkill) parser.parse(PATH, rendered, Map.of("skills/refund-policy/references/windows.md", "30 days.\n"));
        assertThat(back.name()).isEqualTo(skill.name());
        assertThat(back.description()).isEqualTo(skill.description());
        assertThat(back.allowedTools()).isEqualTo(skill.allowedTools());
        assertThat(back.frontmatter()).isEqualTo(skill.frontmatter());
        assertThat(back.body()).isEqualTo(skill.body());
        assertThat(back.references()).isEqualTo(skill.references());
        // Deterministic: a second round produces the same bytes.
        assertThat(serializer.toFiles(back)).isEqualTo(files);
    }

    @Test
    void allowedToolsAcceptsAListAndAMissingIdIsDerivedFromTheSlug() {
        String doc = "---\nname: Tone\ndescription: Voice and tone.\nallowed-tools: [search, 'lookup-order']\n---\nBe kind.\n";
        ParsedSkill a = (ParsedSkill) parser.parse("skills/tone/SKILL.md", doc);
        ParsedSkill b = (ParsedSkill) parser.parse("skills/tone/SKILL.md", doc);
        assertThat(a.allowedTools()).containsExactly("search", "lookup-order");
        assertThat(a.id()).isEqualTo(b.id()).isNotBlank();
    }

    @Test
    void pathsAndCompanions() {
        assertThat(DefinitionKinds.forPath("skills/tone/references/voice.md")).contains(DefinitionKinds.SKILL);
        assertThat(DefinitionKinds.isPrimaryPath("skills/tone/SKILL.md")).isTrue();
        assertThat(DefinitionKinds.isPrimaryPath("skills/tone/references/voice.md")).isFalse();
        assertThat(DefinitionKinds.SKILL.primaryPath("skills/tone/references/voice.md")).isEqualTo("skills/tone/SKILL.md");
        assertThat(DefinitionKinds.isDefinitionPath("skills/tone/notes.txt")).isFalse();
        assertThat(DefinitionKinds.all()).containsSubsequence(DefinitionKinds.SKILL, DefinitionKinds.AGENT);
        assertThatThrownBy(() -> parser.parse("skills/tone/references/voice.md", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> parser.parse("skills/tone/SKILL.md", "no frontmatter")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void crlfAndBodyWithoutTrailingNewlineSurvive() {
        String doc = "---\r\nname: Tone\r\ndescription: Voice.\r\n---\r\nLine one\r\nLast line";
        ParsedSkill skill = (ParsedSkill) parser.parse("skills/tone/SKILL.md", doc);
        assertThat(skill.body()).isEqualTo("Line one\nLast line");
        assertThat(List.of(serializer.toYaml(skill))).allMatch(s -> s.endsWith("Line one\nLast line"));
    }
}
