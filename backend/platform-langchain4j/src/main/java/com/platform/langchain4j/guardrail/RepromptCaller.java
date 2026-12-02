package com.platform.langchain4j.guardrail;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The corrective re-prompt of a reply check: re-sends the exact request that produced the draft (the
 * one {@code FinalCallRecorder} recorded — system prompt, history, user message, tool calls and
 * results) to the same model, with two messages appended: the draft as the assistant's reply and the
 * corrective rule. Nothing before the appended messages changes, so the provider's cached prompt
 * prefix (system message first, see {@code SystemFirstChatMemory}) still matches; the tool list and
 * parameters are kept for the same reason. No tool runs: a reply that asks for a tool is a failed
 * attempt.
 *
 * <p>Fails open: an error, a timeout, an empty reply or a tool call gives {@code null} (the caller
 * keeps the draft).
 */
public final class RepromptCaller {

    private static final Logger log = LoggerFactory.getLogger(RepromptCaller.class);

    /** A usable corrected reply and the call's token usage. */
    public record Result(String text, TokenUsage tokenUsage) {
    }

    /** The model and request that produced the draft (from {@code FinalCallRecorder}). */
    public interface Source {
        StreamingChatModel model();

        ChatRequest lastRequest();
    }

    private final Source source;
    private final Duration timeout;

    public RepromptCaller(Source source, Duration timeout) {
        this.source = source;
        this.timeout = timeout;
    }

    /** {@code null} when no request was recorded (nothing to re-send) or the call failed. */
    public Result reprompt(String draft, String correction) {
        StreamingChatModel model = source == null ? null : source.model();
        ChatRequest last = source == null ? null : source.lastRequest();
        if (model == null || last == null) {
            return null;
        }
        ChatRequest request = correctiveRequest(last, draft, correction);
        CompletableFuture<ChatResponse> future = new CompletableFuture<>();
        try {
            model.chat(request, new StreamingChatResponseHandler() {
                @Override
                public void onPartialResponse(String partialResponse) {
                    // Never streamed: only an approved text reaches the client.
                }

                @Override
                public void onCompleteResponse(ChatResponse completeResponse) {
                    future.complete(completeResponse);
                }

                @Override
                public void onError(Throwable error) {
                    future.completeExceptionally(error);
                }
            });
            ChatResponse response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            AiMessage message = response == null ? null : response.aiMessage();
            if (message == null || message.hasToolExecutionRequests() || message.text() == null || message.text().isBlank()) {
                log.info("Reply-check re-prompt returned no usable text; keeping the draft");
                return new Result(null, response == null ? null : response.tokenUsage());
            }
            return new Result(message.text(), response.tokenUsage());
        } catch (Exception e) {
            log.warn("Reply-check re-prompt failed; keeping the draft: {}", e.toString());
            return null;
        }
    }

    /** {@code last}'s messages + the draft + the correction, same parameters. Package-private for tests. */
    static ChatRequest correctiveRequest(ChatRequest last, String draft, String correction) {
        List<ChatMessage> messages = new ArrayList<>(last.messages());
        messages.add(AiMessage.from(draft == null ? "" : draft));
        messages.add(UserMessage.from(correction));
        return last.toBuilder().messages(messages).build();
    }
}
