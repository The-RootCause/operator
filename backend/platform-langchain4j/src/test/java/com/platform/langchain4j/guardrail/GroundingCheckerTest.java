package com.platform.langchain4j.guardrail;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroundingCheckerTest {

    /** A verifier model answering with {@code answer(request)}. */
    static ChatModel model(Function<ChatRequest, String> answer) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(AiMessage.from(answer.apply(request)))
                        .tokenUsage(new TokenUsage(100, 10)).modelName("verifier-small").build();
            }
        };
    }

    @Test
    void groundedReply() {
        AtomicReference<ChatRequest> seen = new AtomicReference<>();
        GroundingChecker checker = new GroundingChecker(model(r -> {
            seen.set(r);
            return "{\"grounded\": true, \"unsupported\": []}";
        }), Duration.ofSeconds(5));
        GroundingChecker.Result result = checker.check("Your order shipped on Monday.",
                List.of("Tool lookup_order result: {\"status\":\"shipped\",\"day\":\"Monday\"}"));
        assertEquals(GroundingChecker.Verdict.GROUNDED, result.verdict());
        assertFalse(result.flagged());
        assertEquals(110, result.tokenUsage().totalTokenCount());
        assertEquals("verifier-small", result.modelName());
        String prompt = ((UserMessage) seen.get().messages().get(1)).singleText();
        assertTrue(prompt.contains("[1] Tool lookup_order result"));
        assertTrue(prompt.endsWith("Your order shipped on Monday."));
    }

    @Test
    void ungroundedReplyListsTheClaims() {
        GroundingChecker checker = new GroundingChecker(model(r ->
                "Sure: ```json\n{\"grounded\": false, \"unsupported\": [\"refund of 50 EUR\"]}\n```"), Duration.ofSeconds(5));
        GroundingChecker.Result result = checker.check("You get a refund of 50 EUR.", List.of("Knowledge: refunds take 5 days"));
        assertTrue(result.flagged());
        assertEquals(List.of("refund of 50 EUR"), result.unsupported());
    }

    @Test
    void noEvidenceSkipsWithoutCallingTheModel() {
        GroundingChecker checker = new GroundingChecker(model(r -> {
            throw new AssertionError("must not be called");
        }), Duration.ofSeconds(5));
        assertEquals(GroundingChecker.Verdict.SKIPPED, checker.check("Hello! How can I help?", List.of()).verdict());
        assertEquals(GroundingChecker.Verdict.SKIPPED, checker.check("Hello!", List.of(" ")).verdict());
    }

    @Test
    void failsOpenOnErrorsTimeoutsAndUnreadableAnswers() {
        GroundingChecker throwing = new GroundingChecker(model(r -> {
            throw new IllegalStateException("provider down");
        }), Duration.ofSeconds(5));
        GroundingChecker.Result error = throwing.check("Reply.", List.of("evidence"));
        assertEquals(GroundingChecker.Verdict.ERROR, error.verdict());
        assertFalse(error.flagged());

        GroundingChecker slow = new GroundingChecker(model(r -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "{\"grounded\": false}";
        }), Duration.ofMillis(100));
        assertEquals(GroundingChecker.Verdict.ERROR, slow.check("Reply.", List.of("evidence")).verdict());

        GroundingChecker unreadable = new GroundingChecker(model(r -> "I think it is fine"), Duration.ofSeconds(5));
        GroundingChecker.Result r = unreadable.check("Reply.", List.of("evidence"));
        assertEquals(GroundingChecker.Verdict.ERROR, r.verdict());
        assertFalse(r.flagged());

        GroundingChecker noModel = new GroundingChecker(null, Duration.ofSeconds(1));
        assertEquals(GroundingChecker.Verdict.ERROR, noModel.check("Reply.", List.of("evidence")).verdict());
        assertNull(GroundingChecker.parse(null));
    }
}
