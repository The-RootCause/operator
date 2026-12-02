package com.platform.langchain4j.observability;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.api.trace.Span;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TracingChatModelListenerCacheTokensTest {

    @Test
    void anthropicCacheCountsBecomeOpenInferencePromptDetails() {
        Span span = Mockito.mock(Span.class);
        TracingChatModelListener.setTokenCounts(span, AnthropicTokenUsage.builder()
                .inputTokenCount(20).outputTokenCount(7)
                .cacheReadInputTokens(1500).cacheCreationInputTokens(300).build());

        verify(span).setAttribute("llm.token_count.prompt_details.cache_read", 1500L);
        verify(span).setAttribute("llm.token_count.prompt_details.cache_write", 300L);
        // OpenInference: cached tokens are part of the prompt count.
        verify(span).setAttribute("llm.token_count.prompt", 1820L);
        verify(span).setAttribute("llm.token_count.completion", 7L);
        verify(span).setAttribute("llm.token_count.total", 1827L);
    }

    @Test
    void usageWithoutCacheCountsKeepsTheExactPreviousAttributes() {
        Span span = Mockito.mock(Span.class);
        TracingChatModelListener.setTokenCounts(span, new TokenUsage(100, 5));

        verify(span).setAttribute("llm.token_count.prompt", 100L);
        verify(span).setAttribute("llm.token_count.completion", 5L);
        verify(span).setAttribute("llm.token_count.total", 105L);
        verify(span, never()).setAttribute(Mockito.eq("llm.token_count.prompt_details.cache_read"), anyLong());
        verify(span, never()).setAttribute(Mockito.eq("llm.token_count.prompt_details.cache_write"), anyLong());
        Mockito.verifyNoMoreInteractions(span);
    }
}
