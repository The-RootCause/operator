package com.platform.sync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parsed shape of an {@code agents/<slug>/agent.yaml} file.
 *
 * <p><b>Relations</b> ({@code tools}, {@code knowledgeBases}, {@code subagents}) are slug-keyed maps
 * — the same slug-keyed shape the gitless fork/merge engine versions ({@code ForkContentRelations}),
 * so an agent's grants, KB links and edges are portable between environments (ids differ per
 * environment, slugs don't). Values are the YAML-canonical per-relation settings:
 * <ul>
 *   <li>{@code tools}: tool slug → grant constraints ({@code descriptionOverride}, {@code paramBindings});
 *       empty map = a plain grant</li>
 *   <li>{@code knowledgeBases}: KB slug → {@code {retrieval_override?: {top_k, reranker, rerank_keep_top,
 *       min_relevance, weak_hit_threshold}, retrieval_config?: {...}}}</li>
 *   <li>{@code subagents}: child slug → {@code {can_delegate, can_read_output, is_visible,
 *       entry_condition?, exit_condition?, mode?}}</li>
 * </ul>
 * A {@code null} map means <em>undeclared</em> — the file does not say anything about that relation
 * (absent key, or a legacy empty list as old UI saves wrote it) and a sync leaves the stored rows
 * alone. An empty map is authoritative: no relations.
 *
 * <p>The legacy list views ({@link #toolRefs}, {@link #knowledgeBaseRefs}, {@link #subagentRefs})
 * are kept and always consistent with the maps: list-only constructors derive the maps from them.
 *
 * @param id                stable identity, independent of filename/slug
 * @param filePath          path this was parsed from
 * @param blobSha           blob sha this was parsed from
 * @param slug              current filename-derived slug
 * @param modelConfigRef    reference to a model config (by slug or, legacy, its id)
 * @param sharedInstructionsText {@code shared_instructions:} — inherited down the delegate/transfer chain
 * @param guardrailsText    {@code guardrails:} — inherited down the delegate/transfer chain
 * @param runtime           the raw {@code runtime:} block ({@code AgentRuntimeOptions}), {@code null} when absent
 * @param allowHumanHandoff {@code allow_human_handoff:}; null = undeclared
 */
public record ParsedAgent(
        String id,
        String filePath,
        String blobSha,
        String slug,
        String name,
        String description,
        String instructionsText,
        String modelConfigRef,
        List<String> toolRefs,
        List<String> knowledgeBaseRefs,
        List<ParsedSubagentRef> subagentRefs,
        String sharedInstructionsText,
        String guardrailsText,
        Map<String, Object> runtime,
        Map<String, Map<String, Object>> tools,
        Map<String, Map<String, Object>> knowledgeBases,
        Map<String, Map<String, Object>> subagents,
        Boolean allowHumanHandoff
) implements ParsedEntity {

    public ParsedAgent {
        if (tools == null && toolRefs != null && !toolRefs.isEmpty()) {
            tools = new LinkedHashMap<>();
            for (String ref : toolRefs) {
                tools.put(ref, new LinkedHashMap<>());
            }
        }
        if (knowledgeBases == null && knowledgeBaseRefs != null && !knowledgeBaseRefs.isEmpty()) {
            knowledgeBases = new LinkedHashMap<>();
            for (String ref : knowledgeBaseRefs) {
                knowledgeBases.put(ref, new LinkedHashMap<>());
            }
        }
        if (subagents == null && subagentRefs != null && !subagentRefs.isEmpty()) {
            subagents = new LinkedHashMap<>();
            for (ParsedSubagentRef ref : subagentRefs) {
                subagents.put(ref.childRef(), subagentEntry(ref));
            }
        }
        toolRefs = tools == null ? List.of() : List.copyOf(tools.keySet());
        knowledgeBaseRefs = knowledgeBases == null ? List.of() : List.copyOf(knowledgeBases.keySet());
        if (subagents == null) {
            subagentRefs = List.of();
        } else {
            List<ParsedSubagentRef> refs = new ArrayList<>();
            subagents.forEach((child, entry) -> refs.add(subagentRef(child, entry)));
            subagentRefs = List.copyOf(refs);
        }
    }

    /** The YAML-canonical subagent entry (snake_case; DELEGATE mode and blank conditions omitted). */
    public static Map<String, Object> subagentEntry(ParsedSubagentRef ref) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("can_delegate", ref.canDelegate());
        m.put("can_read_output", ref.canReadOutput());
        m.put("is_visible", ref.isVisible());
        if (ref.entryCondition() != null && !ref.entryCondition().isBlank()) {
            m.put("entry_condition", ref.entryCondition());
        }
        if (ref.exitCondition() != null && !ref.exitCondition().isBlank()) {
            m.put("exit_condition", ref.exitCondition());
        }
        if (ref.mode() != null && !ref.mode().isBlank() && !"DELEGATE".equalsIgnoreCase(ref.mode())) {
            m.put("mode", ref.mode().trim().toUpperCase(Locale.ROOT));
        }
        return m;
    }

    /**
     * Reads one subagent entry; accepts snake_case (canonical) and camelCase keys. Defaults match
     * the legacy list form: can_delegate/can_read_output false, is_visible true, mode DELEGATE.
     */
    public static ParsedSubagentRef subagentRef(String childRef, Map<String, Object> entry) {
        Map<String, Object> e = entry == null ? Map.of() : entry;
        String mode = text(e, "mode", "mode");
        if (mode != null && "DELEGATE".equalsIgnoreCase(mode.trim())) {
            mode = null;
        }
        return new ParsedSubagentRef(childRef,
                bool(e, "can_delegate", "canDelegate", false),
                bool(e, "can_read_output", "canReadOutput", false),
                bool(e, "is_visible", "isVisible", true),
                mode == null ? null : mode.trim().toUpperCase(Locale.ROOT),
                text(e, "entry_condition", "entryCondition"),
                text(e, "exit_condition", "exitCondition"));
    }

    private static boolean bool(Map<String, Object> e, String snake, String camel, boolean fallback) {
        Object v = e.containsKey(snake) ? e.get(snake) : e.get(camel);
        return v instanceof Boolean b ? b : fallback;
    }

    private static String text(Map<String, Object> e, String snake, String camel) {
        Object v = e.containsKey(snake) ? e.get(snake) : e.get(camel);
        return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v);
    }
}
