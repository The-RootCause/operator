package com.platform.application.merge.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.gitless.DefinitionDocuments;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The one document model: files ⇄ canonical documents for every definition type (id kept out of
 * the content, KB sources keyed per entry), and the 3-way decision table on those documents.
 */
class DocumentMergeTest {

    private final ObjectMapper json = new ObjectMapper();
    private final DefinitionDocuments documents = new DefinitionDocuments(new YamlConfigFileParser(), new YamlEntitySerializer(), json);

    private static final String AGENT = """
            id: 7d1c0000-0000-0000-0000-000000000001
            name: Helper
            description: Helps
            instructions: Be brief.
            model: chat-default
            tools:
              lookup: {}
            knowledge_bases: {}
            subagents: {}
            """;
    private static final String KB = """
            id: 7d1c0000-0000-0000-0000-000000000002
            embedding_model: embed
            chunking:
              size: 500
            sources:
            - type: url
              uri: https://docs.example.test/a
            - type: upload
              name: guide.pdf
              sha256: abc
            """;

    @Test
    void everyTypeRoundTripsThroughItsCanonicalDocument() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("agents/helper/agent.yaml", AGENT);
        files.put("knowledge/docs/kb.yaml", KB);
        files.put("tools/lookup/tool.yaml", "id: 7d1c0000-0000-0000-0000-000000000003\ndescription: Look up\nkind: HTTP\n"
                + "json_schema: {}\nimplementation:\n  url: https://api.example.test\nparam_bindings: {}\n");
        files.put("skills/tone/SKILL.md", "---\nname: Tone\ndescription: Voice\n---\nBe warm.\n");
        files.put("skills/tone/references/examples.md", "Hello!");
        files.put("variables.yaml", "variables:\n  API_URL:\n    type: string\n    secret: false\n");
        files.put("project.yaml", "main_agent: helper\n");
        files.put("README.md", "not a definition");

        Map<String, DefinitionDocuments.Definition> defs = documents.definitions(files);
        assertThat(defs.keySet()).containsExactly("variables.yaml", "tools/lookup/tool.yaml", "knowledge/docs/kb.yaml",
                "skills/tone/SKILL.md", "agents/helper/agent.yaml", "project.yaml");
        DefinitionDocuments.Definition agent = defs.get("agents/helper/agent.yaml");
        assertThat(agent.id()).isEqualTo("7d1c0000-0000-0000-0000-000000000001");
        assertThat(agent.document().has("id")).isFalse();
        assertThat(defs.get("knowledge/docs/kb.yaml").document().path("sources").fieldNames())
                .toIterable().containsExactlyInAnyOrder("url:https://docs.example.test/a", "upload:guide.pdf");
        assertThat(defs.get("skills/tone/SKILL.md").document().path("references").path("examples.md").asText()).isEqualTo("Hello!");

        for (DefinitionDocuments.Definition d : defs.values()) {
            Map<String, String> rendered = documents.render(d.path(), d.document(), d.id());
            DefinitionDocuments.Definition again = documents.definition(d.path(), rendered);
            assertThat(GitlessDiffService.sameContent(again.document(), d.document())).as(d.path()).isTrue();
            assertThat(again.id()).isEqualTo(d.id());
        }
        assertThat(documents.render("skills/tone/SKILL.md", defs.get("skills/tone/SKILL.md").document(), "s-1"))
                .containsKeys("skills/tone/SKILL.md", "skills/tone/references/examples.md");
    }

    @Test
    void decisionTable() throws Exception {
        var kind = DefinitionKinds.AGENT;
        ObjectNode base = doc("{\"name\":\"H\",\"description\":\"d\",\"instructions\":\"i\",\"tools\":{\"a\":{}}}");
        UUID t = UUID.randomUUID();
        UUID s = UUID.randomUUID();

        assertThat(GitlessDiffService.entry(kind, "h", base, base, base, t, s)).isNull();
        assertThat(GitlessDiffService.entry(kind, "h", base, edit(base, "instructions", "x"), base, t, s).action())
                .isEqualTo(GitlessDiffAction.MODIFIED);
        assertThat(GitlessDiffService.entry(kind, "h", base, base, edit(base, "instructions", "x"), t, s)).isNull();
        assertThat(GitlessDiffService.entry(kind, "h", base, null, base, t, s).action()).isEqualTo(GitlessDiffAction.DELETED);
        assertThat(GitlessDiffService.entry(kind, "h", base, null, edit(base, "name", "N"), t, s).action())
                .isEqualTo(GitlessDiffAction.CONFLICT);
        assertThat(GitlessDiffService.entry(kind, "h", base, edit(base, "name", "N"), null, t, s).action())
                .isEqualTo(GitlessDiffAction.CONFLICT);
        assertThat(GitlessDiffService.entry(kind, "h", base, null, null, t, s)).isNull();
        assertThat(GitlessDiffService.entry(kind, "h", null, base, null, null, s).action()).isEqualTo(GitlessDiffAction.ADDED);
        assertThat(GitlessDiffService.entry(kind, "h", null, base, base, t, s)).isNull();
        assertThat(GitlessDiffService.entry(kind, "h", null, base, edit(base, "name", "N"), t, s).action())
                .isEqualTo(GitlessDiffAction.CONFLICT);

        // Different fields on each side merge; relation entries merge per entry.
        ObjectNode source = edit(base, "instructions", "x");
        ((ObjectNode) source.get("tools")).putObject("b");
        ObjectNode target = edit(base, "description", "D");
        ((ObjectNode) target.get("tools")).putObject("c");
        GitlessEntityDiff merged = GitlessDiffService.entry(kind, "h", base, source, target, t, s);
        assertThat(merged.action()).isEqualTo(GitlessDiffAction.MODIFIED);
        assertThat(merged.mergedContent().path("instructions").asText()).isEqualTo("x");
        assertThat(merged.mergedContent().path("description").asText()).isEqualTo("D");
        assertThat(merged.mergedContent().path("tools").fieldNames()).toIterable().containsExactlyInAnyOrder("a", "b", "c");
        assertThat(merged.path()).isEqualTo("agents/h/agent.yaml");

        // The same field changed differently is a field conflict.
        GitlessEntityDiff conflict = GitlessDiffService.entry(kind, "h", base, edit(base, "instructions", "x"),
                edit(base, "instructions", "y"), t, s);
        assertThat(conflict.action()).isEqualTo(GitlessDiffAction.CONFLICT);
        assertThat(conflict.conflicts()).extracting(GitlessFieldMerge.FieldConflict::path).containsExactly("instructions");

        // Removing every tool on one side keeps an (empty) declaration rather than dropping the field.
        ObjectNode none = base.deepCopy();
        none.putObject("tools");
        ObjectNode other = edit(base, "description", "D");
        GitlessEntityDiff emptied = GitlessDiffService.entry(kind, "h", base, none, other, t, s);
        JsonNode tools = emptied.mergedContent() != null ? emptied.mergedContent().get("tools") : none.get("tools");
        assertThat(tools).isNotNull();
        assertThat(tools.isEmpty()).isTrue();
    }

    /** A merge that removes a KB's last source renders the declared-empty form, which a sync applies. */
    @Test
    void emptyingKnowledgeBaseSourcesSurvivesRenderAndSync() {
        Map<String, String> base = Map.of("knowledge/docs/kb.yaml", KB);
        DefinitionDocuments.Definition before = documents.definition("knowledge/docs/kb.yaml", base);
        ObjectNode emptied = before.document().deepCopy();
        emptied.putObject("sources");
        GitlessEntityDiff entry = GitlessDiffService.entry(DefinitionKinds.KNOWLEDGE_BASE, "docs", before.document(), emptied,
                before.document(), UUID.randomUUID(), UUID.randomUUID());
        assertThat(entry.action()).isEqualTo(GitlessDiffAction.MODIFIED);

        Map<String, String> rendered = documents.render("knowledge/docs/kb.yaml", entry.sourceContent(), before.id());
        com.platform.sync.ParsedKnowledgeBase parsed = (com.platform.sync.ParsedKnowledgeBase)
                new YamlConfigFileParser().parse("knowledge/docs/kb.yaml", rendered.get("knowledge/docs/kb.yaml"));
        assertThat(parsed.sources()).isNotNull().isEmpty(); // declared empty, not "undeclared"
    }

    private ObjectNode doc(String text) throws Exception {
        return (ObjectNode) json.readTree(text);
    }

    private static ObjectNode edit(ObjectNode base, String field, String value) {
        ObjectNode copy = base.deepCopy();
        copy.put(field, value);
        return copy;
    }
}
