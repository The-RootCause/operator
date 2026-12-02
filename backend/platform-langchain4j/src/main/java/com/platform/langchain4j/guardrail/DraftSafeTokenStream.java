package com.platform.langchain4j.guardrail;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A {@link TokenStream} view that only ever streams <b>approved</b> text.
 *
 * <p>Why: with output guardrails, LangChain4j 1.20.0 buffers the model's partial tokens and, once the
 * guardrail chain has run, replays <em>the buffered draft tokens</em> to the partial-response handler —
 * not the text the guardrails approved (see {@code AiServiceStreamingResponseHandler.onCompleteResponse}).
 * A secret that {@link SecretLeakageOutputGuardrail} redacted, or a reply that a reply check rewrote,
 * therefore still reached the client token by token while only the final {@code ChatResponse} carried the
 * approved text.
 *
 * <p>This view collects the replayed draft tokens instead of forwarding them and, on completion:
 * <ul>
 *   <li>if the approved text equals the draft, forwards the draft tokens unchanged (same chunks as before —
 *       an agent without reply checks streams exactly as it always did);</li>
 *   <li>otherwise forwards the approved text as one chunk;</li>
 *   <li>for an immediate-return routing call (the response carries tool calls, the guardrails never ran),
 *       redacts the preface text and forwards that (unless it was already forwarded as an intermediate
 *       response, see below);</li>
 * </ul>
 *
 * <p><b>Text before an intermediate tool call.</b> With output guardrails LangChain4j also buffers the
 * partial tokens of a round that ends in tool calls, and then drops that buffer (the next round gets a new
 * handler; output guardrails only ever run on the final reply). That text is still in the round's
 * {@code AiMessage}, delivered through {@code onIntermediateResponse} before the tools run. This view
 * forwards it there, approved the only way an intermediate text can be (secret redaction — reply checks
 * apply to the final reply only), and separates it from whatever is streamed next with a blank line when
 * it doesn't already end in whitespace (the separator is added lazily, so a hop that ends right after the
 * preface — an immediate-return routing call — has no trailing blank line).
 * then completes with the approved response, whose token usage includes {@code extraUsage} (the reply
 * checks' corrective calls) when given.
 */
public final class DraftSafeTokenStream implements TokenStream {

    private final TokenStream delegate;
    private final Supplier<TokenUsage> extraUsage;
    private final List<String> draftTokens = new ArrayList<>();
    private Consumer<String> partialHandler;
    private BiConsumer<PartialResponse, PartialResponseContext> partialWithContextHandler;
    private Consumer<ChatResponse> completeHandler;
    private Consumer<ChatResponse> intermediateHandler;
    // Text forwarded from the latest intermediate response (to avoid sending an immediate-return preface twice).
    private String lastIntermediateText;
    private boolean pendingSeparator;

    public DraftSafeTokenStream(TokenStream delegate, Supplier<TokenUsage> extraUsage) {
        this.delegate = delegate;
        this.extraUsage = extraUsage;
        delegate.onPartialResponse(this::collect);
    }

    /** Wraps {@code stream}; {@code extraUsage} may be null. */
    public static TokenStream wrap(TokenStream stream, Supplier<TokenUsage> extraUsage) {
        return stream == null ? null : new DraftSafeTokenStream(stream, extraUsage);
    }

    private synchronized void collect(String token) {
        if (token != null) {
            draftTokens.add(token);
        }
    }

    @Override
    public TokenStream onPartialResponse(Consumer<String> handler) {
        this.partialHandler = handler;
        return this;
    }

    @Override
    public TokenStream onPartialResponseWithContext(BiConsumer<PartialResponse, PartialResponseContext> handler) {
        this.partialWithContextHandler = handler;
        return this;
    }

    @Override
    public TokenStream onRetrieved(Consumer<List<Content>> contentHandler) {
        delegate.onRetrieved(contentHandler);
        return this;
    }

    @Override
    public TokenStream onIntermediateResponse(Consumer<ChatResponse> intermediateResponseHandler) {
        this.intermediateHandler = intermediateResponseHandler;
        return this;
    }

    @Override
    public TokenStream beforeToolExecution(Consumer<BeforeToolExecution> beforeToolExecutionHandler) {
        delegate.beforeToolExecution(beforeToolExecutionHandler);
        return this;
    }

    @Override
    public TokenStream onToolExecuted(Consumer<ToolExecution> toolExecuteHandler) {
        delegate.onToolExecuted(toolExecuteHandler);
        return this;
    }

    @Override
    public TokenStream onCompleteResponse(Consumer<ChatResponse> completeResponseHandler) {
        this.completeHandler = completeResponseHandler;
        return this;
    }

    @Override
    public TokenStream onError(Consumer<Throwable> errorHandler) {
        delegate.onError(errorHandler);
        return this;
    }

    @Override
    public TokenStream ignoreErrors() {
        delegate.ignoreErrors();
        return this;
    }

    @Override
    public void start() {
        delegate.onCompleteResponse(this::complete);
        delegate.onIntermediateResponse(this::intermediate);
        delegate.start();
    }

    /** A round that ends in tool calls: forward its (redacted) text before the tools run. */
    private void intermediate(ChatResponse response) {
        AiMessage message = response == null ? null : response.aiMessage();
        String text = message == null ? null : message.text();
        if (text != null && !text.isBlank()) {
            String approved = SecretLeakageOutputGuardrail.redact(text);
            emit(List.of(approved));
            lastIntermediateText = text;
            pendingSeparator = !Character.isWhitespace(approved.charAt(approved.length() - 1));
        }
        if (intermediateHandler != null) {
            intermediateHandler.accept(response);
        }
    }

    private void complete(ChatResponse response) {
        List<String> draft;
        synchronized (this) {
            draft = List.copyOf(draftTokens);
            draftTokens.clear();
        }
        AiMessage message = response == null ? null : response.aiMessage();
        String approved = message == null ? null : message.text();
        ChatResponse out = response;
        if (message != null && message.hasToolExecutionRequests()) {
            // Immediate-return routing tool: the guardrail chain never ran on this preface.
            String preface = approved == null ? null : SecretLeakageOutputGuardrail.redact(approved);
            if (preface != null && !preface.equals(approved)) {
                out = response.toBuilder().aiMessage(AiMessage.from(preface, message.toolExecutionRequests())).build();
            }
            if (preface != null && !preface.isEmpty() && !approved.equals(lastIntermediateText)) {
                emit(List.of(preface));
            }
        } else if (approved != null && approved.equals(String.join("", draft))) {
            emit(draft);
        } else if (approved != null && !approved.isEmpty()) {
            emit(List.of(approved));
        }
        TokenUsage extra = extraUsage == null ? null : extraUsage.get();
        if (extra != null && out != null) {
            TokenUsage total = out.tokenUsage() == null ? extra : TokenUsage.sum(out.tokenUsage(), extra);
            out = out.toBuilder().metadata(out.metadata().toBuilder().tokenUsage(total).build()).build();
        }
        if (completeHandler != null) {
            completeHandler.accept(out);
        }
    }

    private void emit(List<String> chunks) {
        for (String raw : chunks) {
            String chunk = raw;
            if (pendingSeparator && chunk != null && !chunk.isEmpty()) {
                pendingSeparator = false;
                chunk = Character.isWhitespace(chunk.charAt(0)) ? chunk : "\n\n" + chunk;
            }
            if (partialHandler != null) {
                partialHandler.accept(chunk);
            } else if (partialWithContextHandler != null) {
                partialWithContextHandler.accept(new PartialResponse(chunk),
                        new PartialResponseContext(new StreamingHandle() {
                            @Override
                            public void cancel() {
                            }

                            @Override
                            public boolean isCancelled() {
                                return false;
                            }
                        }));
            }
        }
    }
}
