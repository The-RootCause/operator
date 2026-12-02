package com.platform.sync.serialize;

import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedSubagentRef;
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
 * agent.yaml carries the routing fields (shared prompts, runtime block, edge mode) losslessly and only when set. (Non-empty
 * ref lists on purpose: empty lists share one instance and trip SnakeYAML anchors, a separate fix.)
 */
class AgentYamlRoundTripTest {

    private final YamlEntitySerializer serializer = new YamlEntitySerializer();
    private final YamlConfigFileParser parser = new YamlConfigFileParser();

    @Test
    void routingFieldsRoundTrip() {
        Map<String, Object> directTool = new LinkedHashMap<>();
        directTool.put("tool", "request_human_handoff");
        directTool.put("arguments", Map.of("reason", "{{input.reason}}"));
        directTool.put("message", Map.of("select", "{{state.language}}", "cases", Map.of("de", "Gleich."), "default", "Shortly."));
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("inheritGuardrails", false);
        runtime.put("directTool", directTool);
        ParsedAgent agent = new ParsedAgent("11111111-1111-1111-1111-111111111111", "agents/desk/agent.yaml", null, "desk",
                "Desk", "Front desk", "You help.", "22222222-2222-2222-2222-222222222222", List.of("lookup"), List.of("faq"),
                List.of(new ParsedSubagentRef("billing", true, true, true, "TRANSFER", null, null),
                        new ParsedSubagentRef("research", true, false, true, "DELEGATE", null, null)),
                "Be brief.\nUse plain words.", "Never share secrets.", runtime, null, null, null, null);

        String yaml = serializer.toYaml(agent);
        ParsedAgent parsed = (ParsedAgent) parser.parse("agents/desk/agent.yaml", yaml);

        assertEquals("Be brief.\nUse plain words.", parsed.sharedInstructionsText());
        assertEquals("Never share secrets.", parsed.guardrailsText());
        assertEquals(false, parsed.runtime().get("inheritGuardrails"));
        assertEquals(directTool.get("tool"), ((Map<?, ?>) parsed.runtime().get("directTool")).get("tool"));
        assertEquals("TRANSFER", parsed.subagentRefs().get(0).mode());
        assertNull(parsed.subagentRefs().get(1).mode(), "DELEGATE is the default and is not written");
        // Deterministic: re-serializing the parsed entity gives the exact same text.
        assertEquals(yaml, serializer.toYaml(parsed));
        assertTrue(yaml.indexOf("subagents:") < yaml.indexOf("shared_instructions:"));
        assertTrue(yaml.contains("mode: TRANSFER"));
    }

    @Test
    void anAgentWithoutRoutingFieldsSerializesExactlyAsBefore() {
        ParsedAgent legacy = new ParsedAgent("11111111-1111-1111-1111-111111111111", "agents/desk/agent.yaml", null, "desk",
                "Desk", null, "You help.", null, List.of("lookup"), List.of("faq"),
                List.of(new ParsedSubagentRef("billing", true, true, true, null, null, null)), null, null, null, null, null, null, null);
        String yaml = serializer.toYaml(legacy);
        assertFalse(yaml.contains("shared_instructions:"));
        assertFalse(yaml.contains("guardrails:"));
        assertFalse(yaml.contains("runtime:"));
        assertFalse(yaml.contains("mode:"));
        ParsedAgent parsed = (ParsedAgent) parser.parse("agents/desk/agent.yaml", yaml);
        assertNull(parsed.runtime());
        assertNull(parsed.sharedInstructionsText());
        assertEquals(yaml, serializer.toYaml(parsed));
    }
}
