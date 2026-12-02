package com.platform.sync.definition;

import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.platform.sync.definition.DefinitionMaps.castMap;
import static com.platform.sync.definition.DefinitionMaps.requireId;
import static com.platform.sync.definition.DefinitionMaps.sortKeysDeep;
import static com.platform.sync.definition.DefinitionMaps.str;

/**
 * {@code agents/<slug>/agent.yaml}. Relations are slug-keyed maps (see {@link ParsedAgent}); the
 * legacy list forms still parse, a legacy empty list or absent key is "undeclared".
 */
public final class AgentDefinitionKind implements DefinitionKind {

    @Override
    public String key() {
        return "agent";
    }

    @Override
    public String snapshotType() {
        return "AGENT";
    }

    @Override
    public String directory() {
        return "agents";
    }

    @Override
    public String fileName() {
        return "agent.yaml";
    }

    @Override
    public String label() {
        return "Agent";
    }

    @Override
    public String pluralLabel() {
        return "Agents";
    }

    @Override
    public Class<? extends ParsedEntity> parsedType() {
        return ParsedAgent.class;
    }

    @Override
    public List<String> refFields() {
        return List.of("model", "tools", "knowledge_bases", "knowledge_bases.*.retrieval_override.reranker", "subagents",
                "runtime.directTool.tool", "runtime.skills");
    }

    @Override
    public ParsedEntity parse(String filePath, Map<String, Object> raw, String blobSha) {
        String id = requireId(raw, filePath);
        Map<String, Map<String, Object>> tools = relationMap(raw.get("tools"));
        Map<String, Map<String, Object>> knowledgeBases = relationMap(raw.get("knowledge_bases"));
        Map<String, Map<String, Object>> subagents = subagentMap(raw.get("subagents"));
        Boolean allowHumanHandoff = raw.get("allow_human_handoff") instanceof Boolean b ? b
                // A relation-map (current-format) file is authoritative: absence means "off".
                : (raw.get("tools") instanceof Map<?, ?> || raw.get("knowledge_bases") instanceof Map<?, ?>
                        || raw.get("subagents") instanceof Map<?, ?>) ? Boolean.FALSE : null;
        return new ParsedAgent(id, filePath, blobSha, slugOf(filePath),
                str(raw.get("name")), str(raw.get("description")), str(raw.get("instructions")), str(raw.get("model")),
                null, null, null,
                str(raw.get("shared_instructions")), str(raw.get("guardrails")),
                raw.get("runtime") instanceof Map<?, ?> runtime ? castMap(runtime) : null,
                tools, knowledgeBases, subagents, allowHumanHandoff);
    }

    @Override
    public Map<String, Object> toCanonicalMap(ParsedEntity entity) {
        ParsedAgent a = (ParsedAgent) entity;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id());
        m.put("name", a.name());
        m.put("description", a.description());
        m.put("instructions", a.instructionsText());
        m.put("model", a.modelConfigRef());
        // Relations: slug-keyed maps, only when declared (an undeclared relation is omitted, so a
        // parse → serialize round trip never invents an empty one).
        if (a.tools() != null) {
            m.put("tools", relationMapOut(a.tools()));
        }
        if (a.knowledgeBases() != null) {
            m.put("knowledge_bases", relationMapOut(a.knowledgeBases()));
        }
        if (a.subagents() != null) {
            Map<String, Object> subagents = new TreeMap<>();
            a.subagents().forEach((child, entry) ->
                    subagents.put(child, ParsedAgent.subagentEntry(ParsedAgent.subagentRef(child, entry))));
            m.put("subagents", subagents);
        }
        if (Boolean.TRUE.equals(a.allowHumanHandoff())) {
            m.put("allow_human_handoff", true);
        }
        // Only emitted when set, so an agent without them serializes byte-identically to before.
        if (a.sharedInstructionsText() != null && !a.sharedInstructionsText().isBlank()) {
            m.put("shared_instructions", a.sharedInstructionsText());
        }
        if (a.guardrailsText() != null && !a.guardrailsText().isBlank()) {
            m.put("guardrails", a.guardrailsText());
        }
        if (a.runtime() != null && !a.runtime().isEmpty()) {
            m.put("runtime", sortKeysDeep(a.runtime()));
        }
        return m;
    }

    /** Slug-keyed relation map: slugs sorted, each value key-sorted ({} for a null/empty value). */
    private static Map<String, Object> relationMapOut(Map<String, Map<String, Object>> relations) {
        Map<String, Object> out = new TreeMap<>();
        relations.forEach((slug, value) -> out.put(slug, value == null ? new TreeMap<>() : sortKeysDeep(value)));
        return out;
    }

    /**
     * {@code tools:} / {@code knowledge_bases:} — the current slug-keyed map form
     * ({@code slug: {settings}}, null settings = {}), or the legacy list of refs. A legacy
     * <em>empty</em> list (what every UI save wrote before relations were serialized) and an absent
     * key are "undeclared" ({@code null}): a sync must not wipe relations the file never carried.
     */
    static Map<String, Map<String, Object>> relationMap(Object o) {
        if (o instanceof Map<?, ?> map) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v instanceof Map<?, ?> m ? new LinkedHashMap<>(castMap(m)) : new LinkedHashMap<>()));
            return out;
        }
        if (o instanceof List<?> list && !list.isEmpty()) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            list.forEach(item -> out.put(String.valueOf(item), new LinkedHashMap<>()));
            return out;
        }
        return null;
    }

    /** {@code subagents:} — slug-keyed map (current) or the legacy list of {@code {child_ref, ...}} entries. */
    static Map<String, Map<String, Object>> subagentMap(Object o) {
        if (o instanceof Map<?, ?> map) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k),
                    ParsedAgent.subagentEntry(ParsedAgent.subagentRef(String.valueOf(k), v instanceof Map<?, ?> m ? castMap(m) : Map.of()))));
            return out;
        }
        if (o instanceof List<?> list && !list.isEmpty()) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> rawEntry) {
                    Map<String, Object> entry = castMap(rawEntry);
                    String child = str(entry.get("child_ref"));
                    if (child != null && !child.isBlank()) {
                        out.put(child, ParsedAgent.subagentEntry(ParsedAgent.subagentRef(child, entry)));
                    }
                }
            }
            return out;
        }
        return null;
    }
}
