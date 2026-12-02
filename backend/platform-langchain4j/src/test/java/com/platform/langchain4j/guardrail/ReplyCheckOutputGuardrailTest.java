package com.platform.langchain4j.guardrail;

import com.platform.langchain4j.runtime.ReplyGuardrailOptions;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplyCheckOutputGuardrailTest {

    /** Answers each re-prompt with the next queued text (null = error). */
    static final class Reprompts implements StreamingChatModel, RepromptCaller.Source {
        final Deque<String> answers = new ArrayDeque<>();
        final List<ChatRequest> requests = new CopyOnWriteArrayList<>();
        final ChatRequest last;

        Reprompts(ChatRequest last, String... answers) {
            this.last = last;
            this.answers.addAll(List.of(answers));
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            requests.add(request);
            String answer = answers.isEmpty() ? null : answers.poll();
            if (answer == null || answer.equals("<error>")) {
                handler.onError(new IllegalStateException("provider down"));
                return;
            }
            handler.onPartialResponse(answer);
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(answer))
                    .tokenUsage(new TokenUsage(200, 20)).build());
        }

        @Override
        public StreamingChatModel model() {
            return this;
        }

        @Override
        public ChatRequest lastRequest() {
            return last;
        }
    }

    static final ChatRequest LAST = ChatRequest.builder().messages(List.of(
            SystemMessage.from("You are a support agent."),
            UserMessage.from("Wo ist meine Bestellung 42? Bitte schnell antworten"),
            AiMessage.from(List.of(ToolExecutionRequest.builder().id("1").name("lookup_order").arguments("{}").build())),
            ToolExecutionResultMessage.from("1", "lookup_order", "{\"status\":\"shipped\"}"))).build();

    private static ReplyGuardrailOptions sentences(int max, boolean language, int attempts) {
        return new ReplyGuardrailOptions(max, language ? new ReplyGuardrailOptions.LanguageMatch("language") : null,
                false, null, null, null, null, new ReplyGuardrailOptions.Reprompt(attempts, "Use {{language}} only."));
    }

    private static ReplyCheckOutputGuardrail guardrail(ReplyGuardrailOptions options, String customer, String stateLanguage,
                                                       Reprompts source, ChatModel verifier,
                                                       List<ReplyCheckOutputGuardrail.Outcome> outcomes) {
        return new ReplyCheckOutputGuardrail(new ReplyCheckOutputGuardrail.Settings(options, customer,
                () -> stateLanguage, List.of(), () -> Optional.ofNullable(verifier), source, null, outcomes::add));
    }

    @Test
    void passingReplyIsUntouchedAndCostsNothing() {
        Reprompts source = new Reprompts(LAST);
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ReplyCheckOutputGuardrail g = guardrail(sentences(2, false, 1), null, null, source, null, outcomes);
        assertEquals("Shipped.", g.check("Shipped.", List.of()));
        assertEquals("passed", outcomes.get(0).outcome());
        assertTrue(source.requests.isEmpty());
        assertNull(g.drainExtraUsage());
    }

    @Test
    void correctiveRepromptReplacesTheDraftAndKeepsTheCachePrefix() {
        Reprompts source = new Reprompts(LAST, "Ihre Bestellung wurde versandt.");
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ReplyCheckOutputGuardrail g = guardrail(sentences(1, true, 1), "Wo ist meine Bestellung 42? Bitte schnell antworten",
                null, source, null, outcomes);
        String draft = "Ihre Bestellung wurde versandt. Sie kommt bald an. Danke für Ihre Geduld.";

        assertEquals("Ihre Bestellung wurde versandt.", g.check(draft, List.of()));
        ReplyCheckOutputGuardrail.Outcome outcome = outcomes.get(0);
        assertEquals("corrected", outcome.outcome());
        assertEquals(1, outcome.attempts());
        assertEquals("maxSentences", outcome.violations().get(0).rule());
        assertTrue(outcome.finalViolations().isEmpty());
        assertEquals("de", outcome.expectedLanguage());
        assertEquals("customer", outcome.languageSource());

        // The re-prompt is the recorded request unchanged + the draft + the correction (prefix intact).
        ChatRequest sent = source.requests.get(0);
        List<ChatMessage> messages = sent.messages();
        assertEquals(LAST.messages(), messages.subList(0, LAST.messages().size()));
        assertTrue(messages.get(0) instanceof SystemMessage, "system message stays first");
        assertEquals(draft, ((AiMessage) messages.get(messages.size() - 2)).text());
        String correction = ((UserMessage) messages.get(messages.size() - 1)).singleText();
        assertTrue(correction.startsWith("SYSTEM RULE"));
        assertTrue(correction.contains("Write the reply in German"));
        assertTrue(correction.contains("Use German only."), "{{language}} rendered: " + correction);

        // Token accounting: the corrective call's usage is handed to the invocation row once.
        assertEquals(220, g.drainExtraUsage().totalTokenCount());
        assertNull(g.drainExtraUsage());
    }

    @Test
    void aRetryThatFlippedLanguageIsDiscarded() {
        Reprompts source = new Reprompts(LAST, "Your order has shipped.");
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ReplyCheckOutputGuardrail g = guardrail(sentences(1, true, 1), "Wo ist meine Bestellung 42? Bitte schnell antworten",
                null, source, null, outcomes);
        String draft = "Ihre Bestellung wurde versandt. Sie kommt bald an.";
        assertEquals(draft, g.check(draft, List.of()));
        assertEquals("kept_draft", outcomes.get(0).outcome());
        assertEquals(List.of("language_flip"), outcomes.get(0).discarded());
    }

    @Test
    void stateDefaultDecidesTheLanguageWhenTheCustomerTextIsTooShort() {
        Reprompts source = new Reprompts(LAST, "Votre commande a été expédiée hier, merci.");
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ReplyCheckOutputGuardrail g = guardrail(sentences(5, true, 1), "ok", "fr", source, null, outcomes);
        String approved = g.check("Your order has shipped yesterday, thank you for waiting.", List.of());
        assertEquals("Votre commande a été expédiée hier, merci.", approved);
        assertEquals("state", outcomes.get(0).languageSource());
    }

    @Test
    void repromptFailureAndObserveOnlyKeepTheDraft() {
        String draft = "One. Two. Three.";
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        Reprompts failing = new Reprompts(LAST, "<error>");
        assertEquals(draft, guardrail(sentences(1, false, 2), null, null, failing, null, outcomes).check(draft, List.of()));
        assertEquals("kept_draft", outcomes.get(0).outcome());
        assertEquals(List.of("error"), outcomes.get(0).discarded());

        Reprompts unused = new Reprompts(LAST, "One.");
        assertEquals(draft, guardrail(sentences(1, false, 0), null, null, unused, null, outcomes).check(draft, List.of()));
        assertEquals("observed", outcomes.get(1).outcome());
        assertTrue(unused.requests.isEmpty());

        // No recorded request (nothing to re-send): the draft stays.
        Reprompts nothingRecorded = new Reprompts(null, "One.");
        assertEquals(draft, guardrail(sentences(1, false, 1), null, null, nothingRecorded, null, outcomes).check(draft, List.of()));
    }

    @Test
    void groundingFlagsUnsupportedFactsAndFailsOpenWithoutAVerifier() {
        ReplyGuardrailOptions grounding = new ReplyGuardrailOptions(null, null, false, null, null, null,
                new ReplyGuardrailOptions.Grounding(null), null);
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ChatModel verifier = GroundingCheckerTest.model(r -> ((UserMessage) r.messages().get(1)).singleText().contains("tomorrow")
                ? "{\"grounded\": false, \"unsupported\": [\"arrives tomorrow\"]}"
                : "{\"grounded\": true}");
        Reprompts source = new Reprompts(LAST, "Your order has shipped.");
        ReplyCheckOutputGuardrail g = guardrail(grounding, null, null, source, verifier, outcomes);
        // evidence comes from the recorded request's tool results
        assertEquals("Your order has shipped.", g.checkStandalone("Your order has shipped and arrives tomorrow."));
        assertEquals("corrected", outcomes.get(0).outcome());
        assertEquals("grounding", outcomes.get(0).violations().get(0).rule());
        assertEquals("verifier-small", outcomes.get(0).verifierModel());
        // verifier: 2 calls x 110, re-prompt: 220
        assertEquals(440, g.drainExtraUsage().totalTokenCount());

        ReplyCheckOutputGuardrail noVerifier = guardrail(grounding, null, null, new Reprompts(LAST), null, outcomes);
        assertEquals("Arrives tomorrow.", noVerifier.checkStandalone("Arrives tomorrow."));
        assertEquals("passed", outcomes.get(1).outcome());
        assertEquals("error", outcomes.get(1).grounding());
    }

    @Test
    void aBrokenCheckFailsOpen() {
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        ReplyGuardrailOptions options = new ReplyGuardrailOptions(null, new ReplyGuardrailOptions.LanguageMatch("language"),
                false, null, null, null, null, null);
        ReplyCheckOutputGuardrail g = new ReplyCheckOutputGuardrail(new ReplyCheckOutputGuardrail.Settings(options,
                "hello", () -> {
                    throw new IllegalStateException("state store down");
                }, List.of(), Optional::empty, new Reprompts(LAST), null, outcomes::add));
        assertEquals("Some reply text here.", g.check("Some reply text here.", List.of()));
        assertEquals("error", outcomes.get(0).outcome());
    }

    @Test
    void correctedCandidatesAreRedacted() {
        List<ReplyCheckOutputGuardrail.Outcome> outcomes = new CopyOnWriteArrayList<>();
        Reprompts source = new Reprompts(LAST, "Use key sk-test-FAKEFAKEFAKEFAKEFAKEFAKE.");
        String approved = guardrail(sentences(1, false, 1), null, null, source, null, outcomes).check("A. B.", List.of());
        assertEquals("Use key [REDACTED].", approved);
    }
}
