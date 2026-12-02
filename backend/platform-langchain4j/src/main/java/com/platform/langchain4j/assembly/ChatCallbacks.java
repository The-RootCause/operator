package com.platform.langchain4j.assembly;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;

import java.util.List;

/**
 * The subset of {@link dev.langchain4j.service.TokenStream}'s callback shape that
 * {@code platform-application}'s {@code ModelFallbackRetryExecutor} forwards events through, once
 * it has decided a given {@code TokenStream} attempt is the one actually driving this turn (as
 * opposed to a failed pre-stream attempt being retried/failed-over silently).
 *
 * <p>Exists as its own small interface (rather than the caller wiring {@code TokenStream}'s
 * callbacks directly) so the retry/fallback engine can register its own wrapping callbacks on each
 * attempt's real {@code TokenStream}, decide per-attempt whether to retry/fall back or forward, and
 * only ever call into <em>this</em> interface once an attempt's outcome (success, or an
 * unretryable/final failure) is settled — {@code TurnStreamObserver} implements it once and gets
 * the exact same event stream it would have gotten wiring {@code TokenStream} directly, with retry
 * and fallback now happening underneath, transparently.
 */
public interface ChatCallbacks {

    void onPartialResponse(String token);

    void onRetrieved(List<Content> contents);

    void beforeToolExecution(BeforeToolExecution before);

    void onToolExecuted(ToolExecution toolExecution);

    void onCompleteResponse(ChatResponse response);

    /**
     * Called exactly once for a turn that ultimately fails — either because a failure happened
     * after partial output had already streamed (unretryable by this engine's deliberate scope
     * boundary — see {@code ModelFallbackRetryExecutor}'s javadoc) or because every model in the
     * fallback chain has exhausted its retries.
     */
    void onFinalError(Throwable error);
}
