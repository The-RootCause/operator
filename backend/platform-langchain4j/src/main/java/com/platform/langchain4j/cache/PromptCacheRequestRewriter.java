package com.platform.langchain4j.cache;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Adds prompt-cache breakpoints to an outgoing chat request body. Pure and deterministic: the same
 * input body always yields the same output bytes, so a cached prefix stays byte-identical turn over
 * turn. A body that isn't a JSON object with a {@code messages} array is returned unchanged.
 *
 * <p><b>Anthropic Messages API</b> ({@link PromptCacheConfig.Mode#ANTHROPIC}). LangChain4j already
 * marks the last system block and the last tool ({@code cacheSystemMessages}/{@code cacheTools}),
 * but only as {@code {"type":"ephemeral"}}. This adds:
 * <ul>
 *   <li>the configured TTL on every existing {@code cache_control} ({@code "ttl":"1h"});</li>
 *   <li>a top-level {@code cache_control} (Anthropic's automatic caching: the breakpoint follows the
 *       last cacheable block, so the growing conversation history is read back each turn), unless
 *       the body already has one.</li>
 * </ul>
 * At most three breakpoints (tools, system, automatic), under the provider's limit of four, all with
 * the same TTL so the "longer TTL first" ordering rule always holds.
 *
 * <p><b>OpenAI-compatible gateways</b> ({@link PromptCacheConfig.Mode#OPENAI_COMPATIBLE_BLOCKS}).
 * The Chat Completions shape has no cache field, so gateways that front Anthropic-style models take
 * {@code cache_control} on a content block. The rewriter turns string {@code content} into one text
 * block and marks:
 * <ul>
 *   <li>the last leading system message (the stable prefix: instructions, shared prompts);</li>
 *   <li>the last message when it is a user message (the conversation so far).</li>
 * </ul>
 */
public final class PromptCacheRequestRewriter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PromptCacheConfig config;
    private final PromptCacheConfig.Mode mode;

    public PromptCacheRequestRewriter(PromptCacheConfig config, PromptCacheConfig.Mode mode) {
        this.config = config;
        this.mode = mode;
    }

    public String rewrite(String body) {
        if (body == null || body.isBlank() || !config.enabled()) {
            return body;
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (Exception notJson) {
            return body;
        }
        if (!(root instanceof ObjectNode request) || !(request.get("messages") instanceof ArrayNode messages)) {
            return body;
        }
        switch (mode) {
            case ANTHROPIC -> rewriteAnthropic(request);
            case OPENAI_COMPATIBLE_BLOCKS -> rewriteOpenAiCompatible(messages);
            default -> {
                return body;
            }
        }
        try {
            return MAPPER.writeValueAsString(request);
        } catch (Exception e) {
            return body;
        }
    }

    private void rewriteAnthropic(ObjectNode request) {
        if (config.ttl() == PromptCacheConfig.Ttl.ONE_HOUR) {
            applyTtl(request);
        }
        if (!request.has("cache_control")) {
            request.set("cache_control", config.cacheControl());
        }
    }

    /** Sets the TTL on every {@code cache_control} object anywhere in the request. */
    private void applyTtl(JsonNode node) {
        if (node instanceof ObjectNode object) {
            JsonNode cacheControl = object.get("cache_control");
            if (cacheControl instanceof ObjectNode marker) {
                marker.put("ttl", config.ttl().wire());
            }
            object.fields().forEachRemaining(entry -> {
                if (!"cache_control".equals(entry.getKey())) {
                    applyTtl(entry.getValue());
                }
            });
        } else if (node instanceof ArrayNode array) {
            array.forEach(this::applyTtl);
        }
    }

    private void rewriteOpenAiCompatible(ArrayNode messages) {
        int lastLeadingSystem = -1;
        for (int i = 0; i < messages.size(); i++) {
            if ("system".equals(messages.get(i).path("role").asText())) {
                lastLeadingSystem = i;
            } else {
                break;
            }
        }
        if (lastLeadingSystem >= 0) {
            markLastBlock(messages.get(lastLeadingSystem));
        }
        int last = messages.size() - 1;
        if (last > lastLeadingSystem && "user".equals(messages.get(last).path("role").asText())) {
            markLastBlock(messages.get(last));
        }
    }

    private void markLastBlock(JsonNode message) {
        if (!(message instanceof ObjectNode object)) {
            return;
        }
        JsonNode content = object.get("content");
        if (content != null && content.isTextual()) {
            ArrayNode blocks = MAPPER.createArrayNode();
            ObjectNode text = blocks.addObject();
            text.put("type", "text");
            text.put("text", content.asText());
            text.set("cache_control", config.cacheControl());
            object.set("content", blocks);
        } else if (content instanceof ArrayNode blocks && !blocks.isEmpty()
                && blocks.get(blocks.size() - 1) instanceof ObjectNode lastBlock) {
            lastBlock.set("cache_control", config.cacheControl());
        }
    }
}
