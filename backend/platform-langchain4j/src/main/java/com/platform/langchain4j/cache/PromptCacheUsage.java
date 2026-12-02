package com.platform.langchain4j.cache;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.bedrock.BedrockTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Prompt-cache token counts from a provider's usage block, normalized:
 * <ul>
 *   <li>{@code cacheRead}: prompt tokens served from the cache (Anthropic
 *       {@code cache_read_input_tokens}, OpenAI {@code prompt_tokens_details.cached_tokens}, Bedrock
 *       {@code cacheReadInputTokens});</li>
 *   <li>{@code cacheWrite}: prompt tokens written to the cache (Anthropic
 *       {@code cache_creation_input_tokens}, Bedrock {@code cacheWriteInputTokens}); OpenAI reports
 *       no write count, so it stays null there;</li>
 *   <li>{@code promptTotal}: the whole prompt. Anthropic and Bedrock report {@code input_tokens}
 *       as only the uncached remainder, so the total is input + read + write; OpenAI's
 *       {@code prompt_tokens} already includes the cached part.</li>
 * </ul>
 * {@link #NONE} when the usage carries no cache information at all (most providers, or caching that
 * never happened), so callers can skip the attributes entirely.
 */
public record PromptCacheUsage(Integer cacheRead, Integer cacheWrite, Integer promptTotal) {

    public static final PromptCacheUsage NONE = new PromptCacheUsage(null, null, null);

    public boolean present() {
        return cacheRead != null || cacheWrite != null;
    }

    public static PromptCacheUsage from(TokenUsage usage) {
        if (usage instanceof AnthropicTokenUsage anthropic) {
            return separate(usage, anthropic.cacheReadInputTokens(), anthropic.cacheCreationInputTokens());
        }
        if (usage instanceof BedrockTokenUsage bedrock) {
            return separate(usage, bedrock.cacheReadInputTokens(), bedrock.cacheWriteInputTokens());
        }
        if (usage instanceof OpenAiTokenUsage openAi && openAi.inputTokensDetails() != null
                && openAi.inputTokensDetails().cachedTokens() != null) {
            return new PromptCacheUsage(openAi.inputTokensDetails().cachedTokens(), null, usage.inputTokenCount());
        }
        return NONE;
    }

    private static PromptCacheUsage separate(TokenUsage usage, Integer read, Integer write) {
        if (read == null && write == null) {
            return NONE;
        }
        Integer input = usage.inputTokenCount();
        int total = (input == null ? 0 : input) + (read == null ? 0 : read) + (write == null ? 0 : write);
        return new PromptCacheUsage(read, write, total);
    }

    /** {@code {"cacheReadTokens": n, "cacheWriteTokens": n}} with null entries left out; empty when {@link #NONE}. */
    public Map<String, Object> asMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (cacheRead != null) {
            map.put("cacheReadTokens", cacheRead);
        }
        if (cacheWrite != null) {
            map.put("cacheWriteTokens", cacheWrite);
        }
        return map;
    }
}
