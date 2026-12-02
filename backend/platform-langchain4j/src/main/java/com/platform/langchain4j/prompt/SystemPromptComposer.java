package com.platform.langchain4j.prompt;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Builds an agent's system prompt from its own instructions and the prompt layers it inherits down the
 * delegate/transfer chain. Pure and deterministic.
 *
 * <p><b>Fixed order</b> ({@link #compose}):
 * <ol>
 *   <li>{@code instructions} — the agent's own prompt, unchanged and without a heading (an agent with no
 *       shared layers and no conversation sections gets exactly its rendered instructions, as before).</li>
 *   <li>{@code shared_instructions} — {@code ## Shared instructions}, then every effective layer's shared
 *       instructions, outermost ancestor first, the agent's own last.</li>
 *   <li>{@code guardrails} — {@code ## Guardrails}, same layering.</li>
 *   <li>conversation sections supplied by the caller (e.g. the transfer/return note), in the given order.</li>
 * </ol>
 * Sections are separated by one blank line; blank sections are dropped.
 *
 * <p><b>Inheritance switches.</b> Walking the chain root → agent, a layer whose
 * {@code inheritSharedInstructions} (or {@code inheritGuardrails}) is {@code false} discards every layer
 * above it for that kind — for itself and for everything below it — and keeps its own.
 *
 * <p><b>Stable prefix</b> ({@link #composeStablePrefix}): the same sections, but every per-conversation
 * section (one that references {@code state.*}/{@code input.*}/{@code system.*}, or any caller
 * conversation section) moves after the stable ones, each group keeping the fixed order. With no
 * per-conversation sections the result equals {@link #compose} and is byte-identical across
 * conversations of the same agent, which is what a provider prompt cache keys on.
 */
public final class SystemPromptComposer {

    public static final String SHARED_INSTRUCTIONS_HEADING = "## Shared instructions";
    public static final String GUARDRAILS_HEADING = "## Guardrails";

    /** {@code {{state.x}}}, {{#input.y}}, {{ system.z | default:..}} ... — any reference to a per-conversation namespace. */
    private static final Pattern PER_CONVERSATION_REFERENCE =
            Pattern.compile("\\{\\{\\s*[#^/]?\\s*(state|input|system)\\b");

    private SystemPromptComposer() {
    }

    /**
     * @param instructionsTemplate the agent's own raw instructions
     * @param chain                prompt layers root first, the agent itself last (may be empty)
     * @param conversationSections already-rendered per-conversation sections (may be empty)
     * @param render               template renderer ({@code {{...}}} → text) for this turn
     */
    public static String compose(String instructionsTemplate, List<PromptLayer> chain,
                                 List<PromptSection> conversationSections, UnaryOperator<String> render) {
        List<PromptSection> all = sections(instructionsTemplate, chain, conversationSections, render);
        return all.isEmpty() ? renderedOrNull(instructionsTemplate, render) : join(all);
    }

    /** See class javadoc: stable sections first, per-conversation sections last. */
    public static String composeStablePrefix(String instructionsTemplate, List<PromptLayer> chain,
                                             List<PromptSection> conversationSections, UnaryOperator<String> render) {
        List<PromptSection> all = sections(instructionsTemplate, chain, conversationSections, render);
        List<PromptSection> ordered = new ArrayList<>(all.size());
        all.stream().filter(s -> !s.perConversation()).forEach(ordered::add);
        all.stream().filter(PromptSection::perConversation).forEach(ordered::add);
        return ordered.isEmpty() ? renderedOrNull(instructionsTemplate, render) : join(ordered);
    }

    /** The non-blank sections in the fixed order, each flagged stable or per-conversation. */
    public static List<PromptSection> sections(String instructionsTemplate, List<PromptLayer> chain,
                                               List<PromptSection> conversationSections, UnaryOperator<String> render) {
        List<PromptLayer> layers = chain == null ? List.of() : chain;
        List<PromptSection> out = new ArrayList<>();
        add(out, "instructions", instructionsTemplate, render);

        List<String> shared = effective(layers, true);
        if (!shared.isEmpty()) {
            addGroup(out, "shared_instructions", SHARED_INSTRUCTIONS_HEADING, shared, render);
        }
        List<String> guardrails = effective(layers, false);
        if (!guardrails.isEmpty()) {
            addGroup(out, "guardrails", GUARDRAILS_HEADING, guardrails, render);
        }
        if (conversationSections != null) {
            for (PromptSection section : conversationSections) {
                if (section != null && section.text() != null && !section.text().isBlank()) {
                    out.add(new PromptSection(section.key(), section.text().strip(), true));
                }
            }
        }
        return out;
    }

    /** The raw templates of the effective layers (root first) for shared instructions or guardrails. */
    public static List<String> effective(List<PromptLayer> chain, boolean sharedInstructions) {
        List<String> acc = new ArrayList<>();
        for (PromptLayer layer : chain) {
            boolean inherit = sharedInstructions ? layer.inheritSharedInstructions() : layer.inheritGuardrails();
            if (!inherit) {
                acc.clear();
            }
            String text = sharedInstructions ? layer.sharedInstructions() : layer.guardrails();
            if (text != null && !text.isBlank()) {
                acc.add(text);
            }
        }
        return acc;
    }

    static boolean isPerConversation(String template) {
        return template != null && PER_CONVERSATION_REFERENCE.matcher(template).find();
    }

    private static void add(List<PromptSection> out, String key, String template, UnaryOperator<String> render) {
        if (template == null) {
            return;
        }
        String text = render.apply(template);
        if (text == null || text.isBlank()) {
            return;
        }
        out.add(new PromptSection(key, text, isPerConversation(template)));
    }

    private static void addGroup(List<PromptSection> out, String key, String heading, List<String> templates,
                                 UnaryOperator<String> render) {
        List<String> bodies = new ArrayList<>();
        boolean perConversation = false;
        for (String template : templates) {
            String text = render.apply(template);
            if (text != null && !text.isBlank()) {
                bodies.add(text.strip());
                perConversation |= isPerConversation(template);
            }
        }
        if (!bodies.isEmpty()) {
            out.add(new PromptSection(key, heading + "\n" + String.join("\n\n", bodies), perConversation));
        }
    }

    /** No section survived: exactly what the old single-template path produced. */
    private static String renderedOrNull(String instructionsTemplate, UnaryOperator<String> render) {
        return instructionsTemplate == null ? null : render.apply(instructionsTemplate);
    }

    private static String join(List<PromptSection> sections) {
        if (sections.size() == 1 && "instructions".equals(sections.get(0).key())) {
            return sections.get(0).text(); // exactly the rendered instructions, as before
        }
        StringBuilder sb = new StringBuilder();
        for (PromptSection section : sections) {
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            sb.append(section.key().equals("instructions") ? section.text().stripTrailing() : section.text());
        }
        return sb.toString();
    }
}
