package com.platform.langchain4j.cache;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.Provider;

import java.util.Locale;

/**
 * Prompt caching for one model, read from {@code model_configs.params.promptCache}
 * ({@code {"enabled": true, "ttl": "5m" | "1h"}}). A language-model connection's
 * {@code limits.promptCache} is materialized there by {@code ModelConnectionService}, and the key
 * is only written when caching is on, so a model without it behaves (and its requests serialize)
 * exactly as before the feature existed.
 *
 * <p>What "on" does depends on how the provider is reached (see docs/prompt-caching.md):
 * <ul>
 *   <li>{@link Mode#ANTHROPIC}: LangChain4j's native {@code cacheSystemMessages}/{@code cacheTools}
 *       breakpoints, plus the top-level automatic {@code cache_control} for the growing
 *       conversation tail and the TTL, both added by {@link PromptCacheRequestRewriter}.</li>
 *   <li>{@link Mode#OPENAI_COMPATIBLE_BLOCKS}: an OpenAI-compatible gateway that forwards
 *       Anthropic-style content-block {@code cache_control} (the system message and the latest user
 *       message get a breakpoint).</li>
 *   <li>{@link Mode#BEDROCK}: LangChain4j's native Converse {@code cachePoint} after the system
 *       prompt, for Claude and Nova models ({@code ChatModelFactoryImpl.bedrockRequestParameters}).</li>
 *   <li>{@link Mode#PROVIDER_AUTOMATIC}: providers that cache prompt prefixes on their own (OpenAI,
 *       Azure OpenAI). The request body is not touched; turning caching on only keeps the system
 *       message first so the prefix stays identical turn over turn.</li>
 *   <li>{@link Mode#NONE}: anything else; the setting has no effect.</li>
 * </ul>
 */
public record PromptCacheConfig(boolean enabled, Ttl ttl) {

    public static final String PARAM_KEY = "promptCache";
    public static final PromptCacheConfig OFF = new PromptCacheConfig(false, Ttl.FIVE_MINUTES);

    public PromptCacheConfig {
        ttl = ttl == null ? Ttl.FIVE_MINUTES : ttl;
    }

    /** Cache lifetime requested for each breakpoint; providers without a TTL knob ignore it. */
    public enum Ttl {
        FIVE_MINUTES("5m"),
        ONE_HOUR("1h");

        private final String wire;

        Ttl(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        /** {@code "5m"} / {@code "1h"} (case-insensitive); anything else is null. */
        public static Ttl fromWire(String value) {
            if (value == null) {
                return null;
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (Ttl ttl : values()) {
                if (ttl.wire.equals(normalized)) {
                    return ttl;
                }
            }
            return null;
        }
    }

    /** How caching is applied for a provider (see class javadoc). */
    public enum Mode {
        ANTHROPIC,
        OPENAI_COMPATIBLE_BLOCKS,
        BEDROCK,
        PROVIDER_AUTOMATIC,
        NONE
    }

    /** Reads {@code params.promptCache}; absent, malformed or {@code enabled: false} is {@link #OFF}. */
    public static PromptCacheConfig fromParams(JsonNode params) {
        if (params == null || !params.isObject()) {
            return OFF;
        }
        JsonNode node = params.get(PARAM_KEY);
        if (node == null || !node.isObject() || !node.path("enabled").asBoolean(false)) {
            return OFF;
        }
        Ttl ttl = Ttl.fromWire(node.path("ttl").asText(null));
        return new PromptCacheConfig(true, ttl == null ? Ttl.FIVE_MINUTES : ttl);
    }

    public static Mode modeFor(Provider provider) {
        if (provider == null) {
            return Mode.NONE;
        }
        return switch (provider) {
            case ANTHROPIC -> Mode.ANTHROPIC;
            case OPENAI_COMPATIBLE -> Mode.OPENAI_COMPATIBLE_BLOCKS;
            case BEDROCK -> Mode.BEDROCK;
            case OPENAI, AZURE_OPENAI -> Mode.PROVIDER_AUTOMATIC;
            default -> Mode.NONE;
        };
    }

    /** True when the request body is rewritten for this provider (not for automatic/unsupported ones). */
    public boolean rewritesRequests(Provider provider) {
        Mode mode = modeFor(provider);
        return enabled && (mode == Mode.ANTHROPIC || mode == Mode.OPENAI_COMPATIBLE_BLOCKS);
    }

    /** The {@code cache_control} object every breakpoint gets: 5m is the provider default, so no {@code ttl} key. */
    public ObjectNode cacheControl() {
        ObjectNode node =
                JsonNodeFactory.instance.objectNode();
        node.put("type", "ephemeral");
        if (ttl == Ttl.ONE_HOUR) {
            node.put("ttl", ttl.wire());
        }
        return node;
    }
}
