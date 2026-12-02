package com.platform.langchain4j.assembly;

import com.platform.langchain4j.guardrail.ReplyCheckOutputGuardrail;
import com.platform.langchain4j.guardrail.RepromptCaller;
import com.platform.langchain4j.guardrail.SecretLeakageOutputGuardrail;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.output.TokenUsage;

import java.util.List;
import java.util.Set;

/**
 * Remembers the last request an assembled assistant sent to its streaming model, so that one model
 * call can be sent again on its own.
 *
 * <p>Used by {@code ModelFallbackRetryExecutor} for an empty completion that arrives after tool
 * calls: the tools have already run and their results are part of that last request (system
 * prompt, history, user message, the assistant's tool calls, the tool results). Re-sending exactly
 * that request retries the final answer without running any tool again. The whole turn can't be
 * replayed at that point, because tool side effects would happen twice.
 *
 * <p>One recorder per attempt. Only the assembly it is passed to records into it (a delegated
 * subagent is assembled separately and never writes here).
 */
public final class FinalCallRecorder implements RepromptCaller.Source {

    private volatile StreamingChatModel model;
    private volatile ChatRequest lastRequest;
    // Reply checks (runtime.guardrails) of the assembly this recorder belongs to; null = none.
    private volatile ReplyCheckOutputGuardrail replyChecks;

    /** Set by the assembler when the agent has reply checks, so a re-sent final call is checked too. */
    public void replyChecks(ReplyCheckOutputGuardrail replyChecks) {
        this.replyChecks = replyChecks;
    }

    /**
     * The text a re-sent final call may deliver: secret-redacted (as the assistant's guardrail would) and,
     * when the agent has reply checks, run through them (docs/reply-guardrails.md).
     */
    public String finishReply(String text) {
        String redacted = SecretLeakageOutputGuardrail.redact(text);
        ReplyCheckOutputGuardrail checks = replyChecks;
        return checks == null ? redacted : checks.checkStandalone(redacted);
    }

    /** Token usage of reply-check calls not yet counted (null when none); resets it. */
    public TokenUsage drainReplyCheckUsage() {
        ReplyCheckOutputGuardrail checks = replyChecks;
        return checks == null ? null : checks.drainExtraUsage();
    }

    /** {@code delegate}, recording every request sent through it into this recorder. */
    public StreamingChatModel wrap(StreamingChatModel delegate) {
        return new Recording(delegate, this);
    }

    /** Records one call; the decorator does this, tests may call it directly. */
    public void record(StreamingChatModel model, ChatRequest request) {
        this.model = model;
        this.lastRequest = request;
    }

    /** The undecorated model the last request went to (null before any call). */
    @Override
    public StreamingChatModel model() {
        return model;
    }

    /** The last request exactly as the assistant sent it (null before any call). */
    @Override
    public ChatRequest lastRequest() {
        return lastRequest;
    }

    /**
     * The last request reduced to what is portable to another model: messages, tool
     * specifications and tool choice. Model name and sampling parameters stay with each model's
     * own defaults.
     */
    public ChatRequest portableLastRequest() {
        ChatRequest request = lastRequest;
        if (request == null) {
            return null;
        }
        ChatRequest.Builder builder = ChatRequest.builder().messages(request.messages());
        if (request.toolSpecifications() != null && !request.toolSpecifications().isEmpty()) {
            builder.toolSpecifications(request.toolSpecifications());
            if (request.toolChoice() != null) {
                builder.toolChoice(request.toolChoice());
            }
        }
        return builder.build();
    }

    /** Pass-through decorator: everything goes to the delegate, requests are recorded first. */
    static final class Recording implements StreamingChatModel {

        private final StreamingChatModel delegate;
        private final FinalCallRecorder recorder;

        Recording(StreamingChatModel delegate, FinalCallRecorder recorder) {
            this.delegate = delegate;
            this.recorder = recorder;
        }

        @Override
        public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
            recorder.record(delegate, request);
            delegate.chat(request, handler);
        }

        @Override
        public void chat(ChatRequest request, ChatRequestOptions options, StreamingChatResponseHandler handler) {
            recorder.record(delegate, request);
            delegate.chat(request, options, handler);
        }

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            recorder.record(delegate, chatRequest);
            delegate.doChat(chatRequest, handler);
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
}
