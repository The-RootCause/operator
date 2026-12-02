package com.platform.langchain4j.cache;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PromptCacheUsageTest {

    @Test
    void anthropicReadAndWriteAddBackToThePromptTotal() {
        AnthropicTokenUsage usage = AnthropicTokenUsage.builder()
                .inputTokenCount(20).outputTokenCount(7)
                .cacheReadInputTokens(1500).cacheCreationInputTokens(300).build();
        PromptCacheUsage cache = PromptCacheUsage.from(usage);
        assertThat(cache.cacheRead()).isEqualTo(1500);
        assertThat(cache.cacheWrite()).isEqualTo(300);
        assertThat(cache.promptTotal()).isEqualTo(1820);
        assertThat(cache.asMap()).isEqualTo(Map.of("cacheReadTokens", 1500, "cacheWriteTokens", 300));
    }

    @Test
    void anthropicSumsAcrossATurnsModelCalls() {
        TokenUsage first = AnthropicTokenUsage.builder().inputTokenCount(10).outputTokenCount(1)
                .cacheReadInputTokens(0).cacheCreationInputTokens(1000).build();
        TokenUsage second = AnthropicTokenUsage.builder().inputTokenCount(30).outputTokenCount(5)
                .cacheReadInputTokens(1000).cacheCreationInputTokens(40).build();
        PromptCacheUsage cache = PromptCacheUsage.from(TokenUsage.sum(first, second));
        assertThat(cache.cacheRead()).isEqualTo(1000);
        assertThat(cache.cacheWrite()).isEqualTo(1040);
    }

    @Test
    void openAiCachedTokensAreReadsInsideThePromptCount() {
        OpenAiTokenUsage usage = OpenAiTokenUsage.builder()
                .inputTokenCount(2000).outputTokenCount(10).totalTokenCount(2010)
                .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder().cachedTokens(1792).build())
                .build();
        PromptCacheUsage cache = PromptCacheUsage.from(usage);
        assertThat(cache.cacheRead()).isEqualTo(1792);
        assertThat(cache.cacheWrite()).isNull();
        assertThat(cache.promptTotal()).isEqualTo(2000);
        assertThat(cache.asMap()).isEqualTo(Map.of("cacheReadTokens", 1792));
    }

    @Test
    void bedrockCacheReadAndWriteAreMapped() {
        TokenUsage usage = dev.langchain4j.model.bedrock.BedrockTokenUsage.builder()
                .inputTokenCount(15).outputTokenCount(4)
                .cacheReadInputTokens(2048).cacheWriteInputTokens(64).build();
        PromptCacheUsage cache = PromptCacheUsage.from(usage);
        assertThat(cache.cacheRead()).isEqualTo(2048);
        assertThat(cache.cacheWrite()).isEqualTo(64);
        assertThat(cache.promptTotal()).isEqualTo(2127);
        assertThat(PromptCacheUsage.from(dev.langchain4j.model.bedrock.BedrockTokenUsage.builder()
                .inputTokenCount(15).outputTokenCount(4).build()).present()).isFalse();
    }

    @Test
    void usageWithoutCacheInformationIsNone() {
        assertThat(PromptCacheUsage.from(new TokenUsage(10, 5))).isEqualTo(PromptCacheUsage.NONE);
        assertThat(PromptCacheUsage.from(null).present()).isFalse();
        assertThat(PromptCacheUsage.from(AnthropicTokenUsage.builder().inputTokenCount(1).outputTokenCount(1).build()).present())
                .isFalse();
        assertThat(PromptCacheUsage.from(OpenAiTokenUsage.builder().inputTokenCount(1).build()).present()).isFalse();
        assertThat(PromptCacheUsage.NONE.asMap()).isEmpty();
    }
}
