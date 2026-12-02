package com.platform.application.gitless.legacy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <b>Data migration only</b> ({@code GitlessRepositoryBackfill}, V13_2): the content model of the
 * former gitless engine — camelCase per-entity maps built from rows, hashed into
 * {@code environment_fork_snapshots.content_hash}. Kept frozen so an old snapshot can be matched
 * against today's rows (which side, if any, still equals the merge base) while it is converted into
 * an {@code environment_merge_bases} document. Nothing else uses it.
 */
public final class LegacySnapshotContent {

    private LegacySnapshotContent() {
    }

    public static Map<String, Object> agentContent(AgentEntity agent, LegacySnapshotRelations relations) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("slug", agent.getSlug());
        content.put("name", agent.getName());
        content.put("description", agent.getDescription());
        content.put("instructionsText", agent.getInstructionsText());
        content.put("modelConfigId", agent.getModelConfigId() == null ? null : agent.getModelConfigId().toString());
        // The former agents.parent_agent_id column was never written (dropped in V13_4), so this key
        // was always null; it stays so legacy snapshot hashes still match.
        content.put("parentAgentSlug", null);
        // Routing/runtime fields: only present when set, so an agent without them hashes exactly as
        // before these fields existed (no noise diffs against older fork snapshots).
        putIfNotBlank(content, "sharedInstructionsText", agent.getSharedInstructionsText());
        putIfNotBlank(content, "guardrailsText", agent.getGuardrailsText());
        if (agent.getRuntimeOptions() != null && !agent.getRuntimeOptions().isNull() && !agent.getRuntimeOptions().isEmpty()) {
            content.put("runtimeOptions", agent.getRuntimeOptions());
        }
        // agent.yaml `allow_human_handoff`: only when on, so agents without it hash as before.
        if (agent.isAllowHumanHandoff()) {
            content.put("allowHumanHandoff", true);
        }
        putIfNotEmpty(content, "toolGrants", relations.toolGrants(agent));
        putIfNotEmpty(content, "knowledgeBases", relations.knowledgeBaseLinks(agent));
        putIfNotEmpty(content, "subagents", relations.subagents(agent));
        return content;
    }

    private static void putIfNotBlank(Map<String, Object> content, String key, String value) {
        if (value != null && !value.isBlank()) {
            content.put(key, value);
        }
    }

    private static void putIfNotEmpty(Map<String, Object> content, String key, Map<String, Object> value) {
        if (value != null && !value.isEmpty()) {
            content.put(key, value);
        }
    }

    public static Map<String, Object> toolContent(ToolEntity tool) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("slug", tool.getSlug());
        content.put("kind", tool.getKind() == null ? null : tool.getKind().name());
        content.put("description", tool.getDescription());
        content.put("jsonSchema", tool.getJsonSchema());
        content.put("implementationBinding", tool.getImplementationBinding());
        content.put("paramBindings", tool.getParamBindings());
        content.put("triggerGuidance", tool.getTriggerGuidance());
        return content;
    }

    public static Map<String, Object> functionContent(FunctionEntity function) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("slug", function.getSlug());
        content.put("definition", function.getDefinition());
        return content;
    }

    public static Map<String, Object> knowledgeBaseContent(KnowledgeBaseEntity kb, LegacySnapshotRelations relations) {
        Map<String, Object> content = knowledgeBaseContent(kb);
        putIfNotEmpty(content, "sources", relations.sources(kb));
        return content;
    }

    /** The KB's own fields only — prefer {@link #knowledgeBaseContent(KnowledgeBaseEntity, LegacySnapshotRelations)}. */
    private static Map<String, Object> knowledgeBaseContent(KnowledgeBaseEntity kb) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("slug", kb.getSlug());
        content.put("embeddingModelConfigId", kb.getEmbeddingModelConfigId() == null ? null : kb.getEmbeddingModelConfigId().toString());
        content.put("chunkingConfig", kb.getChunkingConfig());
        // Added with pluggable vector stores: only present when set, so snapshots taken before
        // these fields existed still hash identically to an unchanged KB on the built-in store
        // with default retrieval settings (no spurious "modified" in the gitless 3-way diff).
        // Connection ids are project-scoped, hence identical in parent and child environments.
        if (kb.getVectorDatabaseId() != null) {
            content.put("vectorDatabaseId", kb.getVectorDatabaseId().toString());
        }
        if (kb.getRetrievalConfig() != null && !kb.getRetrievalConfig().isNull() && !kb.getRetrievalConfig().isEmpty()) {
            content.put("retrievalConfig", kb.getRetrievalConfig());
        }
        return content;
    }

    public static JsonNode toJsonNode(ObjectMapper objectMapper, Map<String, Object> content) {
        return objectMapper.valueToTree(content);
    }

    public static String contentHash(ObjectMapper objectMapper, Map<String, Object> content) {
        return sha256Hex(toJsonNode(objectMapper, content).toString());
    }

    /**
     * Key-order-independent hash of a JSON tree (object keys sorted recursively) — for comparing
     * content read back from {@code jsonb} (which does not preserve key order) with freshly built
     * content. {@code null} in, {@code null} out.
     */
    public static String canonicalHash(JsonNode node) {
        if (node == null) {
            return null;
        }
        return sha256Hex(canonicalize(node).toString());
    }

    private static JsonNode canonicalize(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = JsonNodeFactory.instance.objectNode();
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            Collections.sort(names);
            for (String name : names) {
                sorted.set(name, canonicalize(node.get(name)));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            node.forEach(child -> array.add(canonicalize(child)));
            return array;
        }
        return node;
    }

    public static String sha256Hex(String canonicalJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is a mandatory JCA algorithm on every JDK distribution -- unreachable in practice.
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
