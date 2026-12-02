package com.platform.langchain4j.assembly;

import com.platform.langchain4j.guardrail.SecretLeakageOutputGuardrail;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NullTextCompletionsTest {

    /** A model that finishes with no text and no tool call (an empty completion). */
    private static final StreamingChatModel EMPTY = new StreamingChatModel() {
        @Override
        public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.builder().build()).build());
        }
    };

    @Test
    void anEmptyCompletionReachesTheCallerInsteadOfFailingInTheOutputGuardrail() throws Exception {
        // Without the wrapper LangChain4j 1.20.0's OutputGuardrailExecutor throws on the null text,
        // so the turn failed instead of reaching the empty-completion retry/fallback.
        Assistant assistant = AiServices.builder(Assistant.class)
                .streamingChatModel(NullTextCompletions.normalize(EMPTY))
                .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
                .outputGuardrails(new SecretLeakageOutputGuardrail())
                .build();
        CompletableFuture<Object> outcome = new CompletableFuture<>();
        assistant.chat("hi").onPartialResponse(t -> { }).onCompleteResponse(outcome::complete)
                .onError(outcome::complete).start();

        Object result = outcome.get(5, TimeUnit.SECONDS);
        assertTrue(result instanceof ChatResponse, "expected a response, got " + result);
        assertEquals("", ((ChatResponse) result).aiMessage().text());
    }

    @Test
    void textAndToolCallResponsesAreUnchanged() {
        ChatResponse text = ChatResponse.builder().aiMessage(AiMessage.from("hello")).build();
        ChatResponse toolCall = ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                .id("1").name("transfer_to_billing").arguments("{}").build())).build();
        assertSame(text, NullTextCompletions.normalize(text));
        assertSame(toolCall, NullTextCompletions.normalize(toolCall));
    }
}
