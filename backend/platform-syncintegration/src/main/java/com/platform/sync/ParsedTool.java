package com.platform.sync;

import com.platform.domain.ToolKind;

import java.util.Map;

/**
 * Parsed shape of a {@code tools/<slug>/tool.yaml} file.
 *
 * @param id                   stable identity, independent of filename/slug
 * @param filePath             path this was parsed from
 * @param blobSha              blob sha this was parsed from
 * @param slug                 current filename-derived slug
 * @param jsonSchema           the tool's parameter JSON Schema, as a plain nested-map tree
 * @param implementationBinding kind-specific binding details (URL/headers for HTTP, server ref
 *                             for MCP, bean name for a Java bean, etc), as a plain nested-map tree
 * @param paramBindings        tool-level default parameter bindings, a sibling field to {@code
 *                             jsonSchema} (never nested inside it), keyed by JSON-Schema property
 *                             name — see {@code Tool.paramBindings}'s javadoc for the shape/design
 * @param triggerGuidance      nullable natural-language "when to use this tool" guidance, git-backed
 *                             like {@code description} — see {@code Tool.triggerGuidance}'s javadoc
 */
public record ParsedTool(
        String id,
        String filePath,
        String blobSha,
        String slug,
        String description,
        ToolKind kind,
        Map<String, Object> jsonSchema,
        Map<String, Object> implementationBinding,
        Map<String, Object> paramBindings,
        String triggerGuidance
) implements ParsedEntity {
}
