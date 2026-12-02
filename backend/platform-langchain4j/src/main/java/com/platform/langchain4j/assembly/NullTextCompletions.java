package com.platform.langchain4j.assembly;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

import java.util.List;
import java.util.Set;

/**
 * Turns a completion with <em>no text and no tool call</em> ({@code AiMessage.text() == null}) into one
 * with empty text before AiServices sees it.
 *
 * <p>Why: LangChain4j 1.20.0 runs output guardrails on such a message and its
 * {@code OutputGuardrailExecutor} cannot handle a null text — a plain {@code success()} NPEs in
 * {@code rewriteResult} ({@code originalText.equals(...)}), a rewritten result fails in
 * {@code OutputGuardrailRequest.withText(null)} ("text cannot be null"). Every agent has
 * {@link com.platform.langchain4j.guardrail.SecretLeakageOutputGuardrail}, so a small local model
 * (seen live with Ollama qwen2.5:3b after a transfer) that returns nothing failed the turn with that
 * exception instead of reaching the empty-completion handling ({@code ModelFallbackRetryExecutor}
 * retries / falls back on an empty completion). Tool-call messages are left untouched (guardrails
 * don't run on them).
 */
public final class NullTextCompletions {

    private NullTextCompletions() {
    }

    public static StreamingChatModel normalize(StreamingChatModel delegate) {
        return delegate == null || delegate instanceof Normalizing ? delegate : new Normalizing(delegate);
    }

    /** {@code response} with {@code ""} text when it has neither text nor a tool call; else itself. */
    static ChatResponse normalize(ChatResponse response) {
        if (response == null || response.aiMessage() == null) {
            return response;
        }
        AiMessage message = response.aiMessage();
        if (message.text() != null || message.hasToolExecutionRequests()) {
            return response;
        }
        return response.toBuilder().aiMessage(message.toBuilder().text("").build()).build();
    }

    static final class Normalizing implements StreamingChatModel {
        private final StreamingChatModel delegate;

        Normalizing(StreamingChatModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
            delegate.chat(request, new Handler(handler));
        }

        @Override
        public void chat(ChatRequest request, ChatRequestOptions options, StreamingChatResponseHandler handler) {
            delegate.chat(request, options, new Handler(handler));
        }

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            delegate.doChat(chatRequest, new Handler(handler));
        }

        @Override
        public ChatRequestParameters defaultRequestParameters() {
            return delegate.defaultRequestParameters();
        }

        @Override
        public List<ChatModelListener> listeners() {
            return delegate.listeners();
        }

        @Override
        public ModelProvider provider() {
            return delegate.provider();
        }

        @Override
        public Set<Capability> supportedCapabilities() {
            return delegate.supportedCapabilities();
        }
    }

    /** Forwards everything; only the complete response is normalised. */
    static final class Handler implements StreamingChatResponseHandler {
        private final StreamingChatResponseHandler delegate;

        Handler(StreamingChatResponseHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onPartialResponse(String partialResponse) {
            delegate.onPartialResponse(partialResponse);
        }

        @Override
        public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
            delegate.onPartialResponse(partialResponse, context);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking) {
            delegate.onPartialThinking(partialThinking);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
            delegate.onPartialThinking(partialThinking, context);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall) {
            delegate.onPartialToolCall(partialToolCall);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
            delegate.onPartialToolCall(partialToolCall, context);
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall completeToolCall) {
            delegate.onCompleteToolCall(completeToolCall);
        }

        @Override
        public void onUnmappedRawEvent(Object rawEvent) {
            delegate.onUnmappedRawEvent(rawEvent);
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
            delegate.onCompleteResponse(normalize(completeResponse));
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }
    }
}
