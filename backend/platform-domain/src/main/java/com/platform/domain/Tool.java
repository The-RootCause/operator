package com.platform.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * A tool definition, materialized from the git-tracked {@code tools/<slug>/tool.yaml} file:
 * a JSON Schema for its parameters plus an implementation binding describing how a call is
 * actually dispatched (HTTP endpoint, MCP server, Java bean, or a LangChain4j built-in).
 *
 * @param paramBindings   tool-level (git-backed) default parameter bindings, a sibling field to
 *                        {@code jsonSchema} rather than nested inside it — a JSON object keyed by
 *                        JSON-Schema property name, each value shaped
 *                        {@code {"source": "AGENT"|"STATE"|"GLOBAL"|"SECRET", "stateKey"|"varKey": "...", "fallback": ...}}.
 *                        See {@code platform-langchain4j/CLAUDE.md}'s "Per-grant parameter bindings"
 *                        section (extended for this tool-level layer) and
 *                        {@code com.platform.langchain4j.variables.ToolParamBindingResolver} for the
 *                        full resolution semantics. Never exposed to the LLM as a fillable property
 *                        for any source other than {@code AGENT} (the default for a parameter with
 *                        no entry at all). Nullable/empty — no tool-level defaults set.
 * @param triggerGuidance nullable natural-language description of WHEN this tool should be used —
 *                        git-backed like {@code description}, mirroring {@link SubagentEdge#entryCondition}'s
 *                        javadoc pattern. Folded into the tool's function-calling description
 *                        (see {@code ToolSpecFactoryImpl.specificationFor}) rather than replacing it.
 */
public record Tool(
        UUID id,
        UUID environmentId,
        String slug,
        String filePath,
        ToolKind kind,
        JsonNode jsonSchema,
        String description,
        JsonNode implementationBinding,
        JsonNode paramBindings,
        String triggerGuidance,
        String sourceCommitSha,
        String sourceBlobSha,
        SyncStatus syncStatus,
        Instant updatedAt,
        /* URL of the open pull request proposing a change to this tool; null when none. */
        String pendingPrUrl
) {
}
