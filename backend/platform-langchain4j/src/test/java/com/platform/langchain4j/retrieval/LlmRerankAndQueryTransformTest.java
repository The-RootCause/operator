package com.platform.langchain4j.retrieval;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LLM listwise re-ranker parsing + fail-open, and the contextual query rewrite's fail-open. */
class LlmRerankAndQueryTransformTest {

    /** A scripted ChatModel: answers with {@code reply(request)}, recording every request. */
    static final class ScriptedModel implements ChatModel {
        final List<ChatRequest> requests = new ArrayList<>();
        final Function<ChatRequest, String> reply;

        ScriptedModel(Function<ChatRequest, String> reply) {
            this.reply = reply;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            requests.add(request);
            return ChatResponse.builder().aiMessage(AiMessage.from(reply.apply(request))).build();
        }
    }

    private static List<TextSegment> passages(String... texts) {
        return java.util.Arrays.stream(texts).map(TextSegment::from).toList();
    }

    // ------------------------------------------------------------------ LLM listwise re-ranker

    @Test
    void parsesRankingObjectInsideFencesAndProse() {
        assertEquals(Optional.of(List.of(2, 0, 1)), LlmListwiseScoringModel.parseRanking("{\"ranking\": [3, 1, 2]}", 3));
        assertEquals(Optional.of(List.of(1, 0)),
                LlmListwiseScoringModel.parseRanking("Sure!\n```json\n{\"ranking\": [\"[2]\", \"1\"]}\n```", 3));
        assertEquals(Optional.of(List.of(1)), LlmListwiseScoringModel.parseRanking("[2]", 3));
        // Out of range and duplicates are ignored.
        assertEquals(Optional.of(List.of(0)), LlmListwiseScoringModel.parseRanking("{\"ranking\": [1, 1, 9, 0]}", 3));
        // "Nothing relevant" is a valid answer.
        assertEquals(Optional.of(List.of()), LlmListwiseScoringModel.parseRanking("{\"ranking\": []}", 3));
    }

    @Test
    void rejectsUnusableAnswers() {
        assertEquals(Optional.empty(), LlmListwiseScoringModel.parseRanking(null, 3));
        assertEquals(Optional.empty(), LlmListwiseScoringModel.parseRanking("The second passage is best.", 3));
        assertEquals(Optional.empty(), LlmListwiseScoringModel.parseRanking("{\"ranking\": [7, 8]}", 3));
    }

    @Test
    void positionsBecomeScoresAndOmittedPassagesScoreZero() {
        ScriptedModel model = new ScriptedModel(r -> "{\"ranking\": [3, 1]}");
        List<Double> scores = new LlmListwiseScoringModel(model, "test").scoreAll(passages("a", "b", "c"), "q").content();
        assertEquals(List.of(1.0 - 1.0 / 3, 0.0, 1.0), scores);
        String prompt = ((UserMessage) model.requests.get(0).messages().get(1)).singleText();
        assertTrue(prompt.contains("Question: q"));
        assertTrue(prompt.contains("[3] c"));
    }

    @Test
    void failsOpenToRetrievalOrderOnGarbageOrErrors() {
        List<Double> garbage = new LlmListwiseScoringModel(new ScriptedModel(r -> "I cannot rank these."), "t")
                .scoreAll(passages("a", "b"), "q").content();
        assertEquals(List.of(1.0, 0.5), garbage);

        List<Double> failing = new LlmListwiseScoringModel(new ScriptedModel(r -> {
            throw new IllegalStateException("timeout");
        }), "t").scoreAll(passages("a", "b", "c", "d"), "q").content();
        assertEquals(List.of(1.0, 0.75, 0.5, 0.25), failing);
    }

    @Test
    void longPassagesAreTruncatedInThePrompt() {
        String prompt = LlmListwiseScoringModel.prompt("q", passages("x".repeat(5000)));
        assertTrue(prompt.length() < LlmListwiseScoringModel.MAX_PASSAGE_CHARS + 100);
    }

    // ------------------------------------------------------------------ contextual query rewrite

    private static Query withHistory(String text, List<ChatMessage> history) {
        return Query.from(text, Metadata.from(UserMessage.from(text), "conv", history));
    }

    @Test
    void rewritesAFollowUpUsingRecentTurns() {
        ScriptedModel model = new ScriptedModel(r -> "\"price of the premium support plan\"\n");
        List<ChatMessage> history = List.of(UserMessage.from("Tell me about the premium support plan"),
                AiMessage.from("It includes 24/7 help."), UserMessage.from("how much is it?"));

        Query out = new ContextualQueryTransformer(model, 3).transform(withHistory("how much is it?", history)).iterator().next();

        assertEquals("price of the premium support plan", out.text());
        String prompt = ((UserMessage) model.requests.get(0).messages().get(1)).singleText();
        assertTrue(prompt.contains("User: Tell me about the premium support plan"));
        assertTrue(prompt.contains("Assistant: It includes 24/7 help."));
        assertEquals(1, prompt.split("how much is it\\?", -1).length - 1, "latest message appears once");
    }

    @Test
    void noHistoryMeansNoModelCall() {
        ScriptedModel model = new ScriptedModel(r -> "rewritten");
        Query q = withHistory("hello", List.of(UserMessage.from("hello")));
        assertEquals("hello", new ContextualQueryTransformer(model, 3).transform(q).iterator().next().text());
        assertTrue(model.requests.isEmpty());
    }

    @Test
    void failsOpenOnErrorsBlankOrRunawayAnswers() {
        List<ChatMessage> history = List.of(UserMessage.from("first"), AiMessage.from("answer"));
        Query q = withHistory("and then?", history);

        ScriptedModel throwing = new ScriptedModel(r -> {
            throw new IllegalStateException("model down");
        });
        assertEquals("and then?", new ContextualQueryTransformer(throwing, 3).transform(q).iterator().next().text());
        assertEquals("and then?", new ContextualQueryTransformer(new ScriptedModel(r -> "   "), 3).transform(q).iterator().next().text());
        assertEquals("and then?", new ContextualQueryTransformer(new ScriptedModel(r -> "x".repeat(900)), 3)
                .transform(q).iterator().next().text());
        assertNull(ContextualQueryTransformer.clean(""));
    }

    @Test
    void keepsOnlyTheLastTurns() {
        ContextualQueryTransformer t = new ContextualQueryTransformer(new ScriptedModel(r -> "x"), 1);
        String transcript = t.transcript(List.of(UserMessage.from("one"), AiMessage.from("two"),
                UserMessage.from("three"), AiMessage.from("four")), "five");
        assertEquals("User: three\nAssistant: four\n", transcript);
    }
}
