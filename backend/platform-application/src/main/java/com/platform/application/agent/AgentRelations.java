package com.platform.application.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * An agent's relations in their git-canonical form — exactly what {@code agent.yaml} carries
 * (see {@link com.platform.sync.ParsedAgent}'s javadoc): slug-keyed tool grants, knowledge-base
 * links and subagent edges, plus {@code allow_human_handoff}. Slugs, never ids, so the same value is
 * meaningful in every environment of a project.
 *
 * <p>Built from the database by {@link AgentRelationsService#read}, written back by
 * {@link AgentRelationsService#apply}; {@code with*} return modified copies for the relation
 * endpoints' full-replace semantics.
 */
public record AgentRelations(
        Map<String, Map<String, Object>> tools,
        Map<String, Map<String, Object>> knowledgeBases,
        Map<String, Map<String, Object>> subagents,
        boolean allowHumanHandoff) {

    public static final AgentRelations EMPTY = new AgentRelations(Map.of(), Map.of(), Map.of(), false);

    public AgentRelations {
        tools = sorted(tools);
        knowledgeBases = sorted(knowledgeBases);
        subagents = sorted(subagents);
    }

    public AgentRelations withTools(Map<String, Map<String, Object>> next) {
        return new AgentRelations(next, knowledgeBases, subagents, allowHumanHandoff);
    }

    public AgentRelations withKnowledgeBases(Map<String, Map<String, Object>> next) {
        return new AgentRelations(tools, next, subagents, allowHumanHandoff);
    }

    public AgentRelations withSubagents(Map<String, Map<String, Object>> next) {
        return new AgentRelations(tools, knowledgeBases, next, allowHumanHandoff);
    }

    public AgentRelations withAllowHumanHandoff(boolean next) {
        return new AgentRelations(tools, knowledgeBases, subagents, next);
    }

    private static Map<String, Map<String, Object>> sorted(Map<String, Map<String, Object>> in) {
        Map<String, Map<String, Object>> out = new TreeMap<>();
        if (in != null) {
            in.forEach((k, v) -> out.put(k, v == null ? new LinkedHashMap<>() : new LinkedHashMap<>(v)));
        }
        return out;
    }
}
