package com.platform.langchain4j.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemPromptComposerTest {

    /** A stand-in for VariableResolver: replaces {{state.name}} with a per-conversation value. */
    private static UnaryOperator<String> render(String name) {
        return template -> template.replace("{{state.name}}", name).replace("{{vars.brand}}", "Example");
    }

    private static PromptLayer layer(String slug, String shared, String guardrails) {
        return new PromptLayer(UUID.randomUUID(), slug, shared, guardrails, true, true);
    }

    @Test
    void anAgentWithoutLayersGetsExactlyItsInstructions() {
        assertEquals("You help.\n", SystemPromptComposer.compose("You help.\n",
                List.of(layer("a", null, " ")), List.of(), render("x")));
        assertNull(SystemPromptComposer.compose(null, List.of(), List.of(), render("x")));
        assertEquals("", SystemPromptComposer.compose("", List.of(), List.of(), render("x")));
    }

    @Test
    void fixedOrderInstructionsSharedGuardrailsThenConversationSections() {
        List<PromptLayer> chain = List.of(
                layer("root", "Use {{vars.brand}} tone.", "Never share secrets."),
                layer("billing", "Quote invoice numbers.", "Never promise refunds."));
        String prompt = SystemPromptComposer.compose("You are billing.", chain,
                List.of(new PromptSection("routing", "## Conversation routing\nTransferred.", true)), render("x"));
        assertEquals("""
                You are billing.

                ## Shared instructions
                Use Example tone.

                Quote invoice numbers.

                ## Guardrails
                Never share secrets.

                Never promise refunds.

                ## Conversation routing
                Transferred.""", prompt);
    }

    @Test
    void inheritanceSwitchesDropTheLayersAbove() {
        PromptLayer root = layer("root", "Root shared.", "Root guardrail.");
        PromptLayer middle = new PromptLayer(UUID.randomUUID(), "middle", "Middle shared.", "Middle guardrail.", false, true);
        PromptLayer leaf = new PromptLayer(UUID.randomUUID(), "leaf", "Leaf shared.", null, true, false);
        List<PromptLayer> chain = List.of(root, middle, leaf);
        assertEquals(List.of("Middle shared.", "Leaf shared."), SystemPromptComposer.effective(chain, true),
                "middle stops inheriting shared instructions, for itself and below");
        assertEquals(List.of(), SystemPromptComposer.effective(chain, false),
                "leaf stops inheriting guardrails and has none of its own");
        String prompt = SystemPromptComposer.compose("Leaf.", chain, List.of(), render("x"));
        assertFalse(prompt.contains("Root"));
        assertFalse(prompt.contains("## Guardrails"));
    }

    @Test
    void stablePrefixMovesPerConversationSectionsLast() {
        List<PromptLayer> chain = List.of(layer("root", "Greet {{state.name}}.", "Be safe."));
        String compose = SystemPromptComposer.compose("You help.", chain,
                List.of(new PromptSection("routing", "Routing note.", true)), render("Ada"));
        String stable = SystemPromptComposer.composeStablePrefix("You help.", chain,
                List.of(new PromptSection("routing", "Routing note.", true)), render("Ada"));
        assertTrue(compose.indexOf("Greet Ada") < compose.indexOf("Be safe."), "compose keeps the fixed order");
        assertTrue(stable.indexOf("Be safe.") < stable.indexOf("Greet Ada"), "per-conversation shared layer moves last");
        assertTrue(stable.endsWith("Routing note."));
        assertTrue(stable.startsWith("You help.\n\n## Guardrails\nBe safe."));
    }

    @Test
    void stablePrefixIsByteIdenticalAcrossConversationsWhenNothingIsPerConversation() {
        List<PromptLayer> chain = List.of(layer("root", "Use {{vars.brand}} tone.", "Be safe."));
        String first = SystemPromptComposer.composeStablePrefix("You help.", chain, List.of(), render("Ada"));
        String second = SystemPromptComposer.composeStablePrefix("You help.", chain, List.of(), render("Grace"));
        assertEquals(first, second);
        assertEquals(SystemPromptComposer.compose("You help.", chain, List.of(), render("Ada")), first);
    }

    @Test
    void sectionsAreFlaggedByTheNamespacesTheyReference() {
        List<PromptSection> sections = SystemPromptComposer.sections("Hi {{ state.name }}", List.of(
                layer("root", "Brand {{vars.brand}}", "Reason {{#input.reason}}x{{/input.reason}}")), List.of(), render("Ada"));
        assertTrue(sections.get(0).perConversation());
        assertFalse(sections.get(1).perConversation());
        assertTrue(sections.get(2).perConversation());
        assertTrue(SystemPromptComposer.isPerConversation("{{system.vf_now}}"));
        assertFalse(SystemPromptComposer.isPerConversation("{{vars.x}} and {{ statement }}"));
    }
}
