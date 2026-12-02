package com.platform.sync.serialize;

import com.platform.sync.ParsedAgent;
import com.platform.sync.parsing.YamlConfigFileParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * agent.yaml carries the agent's relations (tool grants + constraints, KB links + retrieval override,
 * subagent edges with every flag/condition/mode, allow_human_handoff) slug-keyed and losslessly, and
 * still reads the legacy list form.
 */
class AgentRelationsYamlTest {

    private static final String ID = "11111111-1111-1111-1111-111111111111";
    private static final String PATH = "agents/desk/agent.yaml";

    private final YamlEntitySerializer serializer = new YamlEntitySerializer();
    private final YamlConfigFileParser parser = new YamlConfigFileParser();

    private static ParsedAgent agent(Map<String, Map<String, Object>> tools, Map<String, Map<String, Object>> kbs,
                                     Map<String, Map<String, Object>> subagents, Boolean handoff) {
        return new ParsedAgent(ID, PATH, null, "desk", "Desk", null, "You help.", "chat-default",
                null, null, null, null, null, null, tools, kbs, subagents, handoff);
    }

    @Test
    void relationsRoundTripLosslessly() {
        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("descriptionOverride", "Look up one order");
        constraints.put("paramBindings", Map.of("customer_id", Map.of("source", "state", "key", "customer.id")));
        Map<String, Map<String, Object>> tools = new LinkedHashMap<>();
        tools.put("lookup-order", constraints);
        tools.put("search", new LinkedHashMap<>());

        Map<String, Object> override = new LinkedHashMap<>();
        override.put("top_k", 3);
        override.put("reranker", "none");
        override.put("min_relevance", 0.35);
        override.put("weak_hit_threshold", 0.6);
        Map<String, Map<String, Object>> kbs = Map.of("knowledge-base", new LinkedHashMap<>(Map.of("retrieval_override", override)));

        Map<String, Object> billing = new LinkedHashMap<>();
        billing.put("can_delegate", true);
        billing.put("can_read_output", false);
        billing.put("is_visible", true);
        billing.put("entry_condition", "The caller asks about invoices");
        billing.put("exit_condition", "The invoice question is answered");
        billing.put("mode", "TRANSFER");
        Map<String, Object> research = new LinkedHashMap<>(Map.of("can_delegate", true, "can_read_output", true, "is_visible", false));
        Map<String, Map<String, Object>> subagents = new LinkedHashMap<>();
        subagents.put("research", research);
        subagents.put("billing", billing);

        String yaml = serializer.toYaml(agent(tools, kbs, subagents, true));
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, yaml);

        assertEquals(constraints, parsed.tools().get("lookup-order"));
        assertEquals(Map.of(), parsed.tools().get("search"));
        assertEquals(override, parsed.knowledgeBases().get("knowledge-base").get("retrieval_override"));
        assertEquals(billing, parsed.subagents().get("billing"));
        assertEquals(research, parsed.subagents().get("research"));
        assertEquals(Boolean.TRUE, parsed.allowHumanHandoff());
        assertEquals(List.of("lookup-order", "search"), parsed.toolRefs());
        assertEquals("TRANSFER", parsed.subagentRefs().stream().filter(r -> r.childRef().equals("billing")).findFirst().orElseThrow().mode());
        assertEquals("The caller asks about invoices",
                parsed.subagentRefs().stream().filter(r -> r.childRef().equals("billing")).findFirst().orElseThrow().entryCondition());
        // Deterministic: slugs sorted, re-serializing gives the same bytes.
        assertEquals(yaml, serializer.toYaml(parsed));
        assertTrue(yaml.indexOf("  billing:") < yaml.indexOf("  research:"));
        assertTrue(yaml.contains("allow_human_handoff: true"));
    }

    @Test
    void emptyRelationsAreAuthoritativeAndHandoffDefaultsOff() {
        String yaml = serializer.toYaml(agent(Map.of(), Map.of(), Map.of(), false));
        assertTrue(yaml.contains("tools:"), yaml);
        assertFalse(yaml.contains("allow_human_handoff"));
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, yaml);
        assertEquals(Map.of(), parsed.tools());
        assertEquals(Map.of(), parsed.knowledgeBases());
        assertEquals(Map.of(), parsed.subagents());
        // A slug-keyed file is authoritative: no allow_human_handoff key = off.
        assertEquals(Boolean.FALSE, parsed.allowHumanHandoff());
    }

    @Test
    void emptyMapsAreWrittenInlineAndRoundTripByteIdentically() {
        Map<String, Map<String, Object>> tools = new LinkedHashMap<>();
        tools.put("search", new LinkedHashMap<>());
        String yaml = serializer.toYaml(agent(tools, Map.of(), Map.of(), false));
        assertTrue(yaml.contains("\nknowledge_bases: {}\n"), yaml);
        assertTrue(yaml.contains("\nsubagents: {}\n"), yaml);
        assertTrue(yaml.contains("\n  search: {}\n"), yaml);
        assertFalse(yaml.contains("{\n"), yaml);
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, yaml);
        // Declared empty stays declared empty (authoritative), not undeclared.
        assertEquals(Map.of(), parsed.knowledgeBases());
        assertEquals(Map.of(), parsed.subagents());
        assertEquals(Map.of(), parsed.tools().get("search"));
        assertEquals(yaml, serializer.toYaml(parsed));
        assertEquals(yaml, serializer.toYaml(agent(tools, Map.of(), Map.of(), false)));
    }

    @Test
    void legacyMultiLineEmptyMapsStillParseAsDeclaredEmpty() {
        String legacy = "id: " + ID + "\nname: Desk\ntools: {\n  }\nknowledge_bases: {\n  }\n";
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, legacy);
        assertEquals(Map.of(), parsed.tools());
        assertEquals(Map.of(), parsed.knowledgeBases());
        assertTrue(serializer.toYaml(parsed).contains("\ntools: {}\n"));
    }

    @Test
    void undeclaredRelationsAreOmittedNotInvented() {
        String yaml = serializer.toYaml(agent(null, null, null, null));
        assertFalse(yaml.contains("tools:"));
        assertFalse(yaml.contains("knowledge_bases:"));
        assertFalse(yaml.contains("subagents:"));
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, yaml);
        assertNull(parsed.tools());
        assertNull(parsed.allowHumanHandoff());
    }

    @Test
    void legacyListFormIsStillRead() {
        String legacy = """
                id: %s
                name: Desk
                instructions: You help.
                model: 22222222-2222-2222-2222-222222222222
                tools: [lookup-order, 33333333-3333-3333-3333-333333333333]
                knowledge_bases: [faq]
                subagents:
                  - child_ref: billing
                    can_delegate: true
                    can_read_output: true
                    is_visible: false
                    mode: TRANSFER
                """.formatted(ID);
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, legacy);
        assertEquals(List.of("lookup-order", "33333333-3333-3333-3333-333333333333"), List.copyOf(parsed.tools().keySet()));
        assertEquals(Map.of(), parsed.knowledgeBases().get("faq"));
        assertEquals(Map.of("can_delegate", true, "can_read_output", true, "is_visible", false, "mode", "TRANSFER"),
                parsed.subagents().get("billing"));
        // A legacy file says nothing about the handoff switch: keep what's stored.
        assertNull(parsed.allowHumanHandoff());
    }

    @Test
    void legacyEmptyListsAreUndeclaredSoASyncDoesNotWipeRelations() {
        // Exactly what every UI save wrote before relations were serialized.
        String legacy = "id: " + ID + "\nname: Desk\ntools: []\nknowledge_bases: []\nsubagents: []\n";
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, legacy);
        assertNull(parsed.tools());
        assertNull(parsed.knowledgeBases());
        assertNull(parsed.subagents());
        assertNull(parsed.allowHumanHandoff());
    }

    @Test
    void camelCaseSubagentKeysAreAccepted() {
        String yaml = """
                id: %s
                name: Desk
                subagents:
                  billing: {canDelegate: true, canReadOutput: true, isVisible: true, entryCondition: Invoices, mode: delegate}
                """.formatted(ID);
        ParsedAgent parsed = (ParsedAgent) parser.parse(PATH, yaml);
        assertEquals(Map.of("can_delegate", true, "can_read_output", true, "is_visible", true, "entry_condition", "Invoices"),
                parsed.subagents().get("billing"));
    }
}
