package com.platform.langchain4j.guardrail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code grounding} reply check: an LLM verifier (a cheaper model, see
 * {@code GuardrailVerifierModelResolver}) reads the turn's evidence — tool results and retrieved
 * knowledge-base chunks — and says whether every factual claim in the reply is supported by it.
 *
 * <p>Fails open: no evidence → {@link Verdict#SKIPPED} (a general answer has nothing to be grounded in);
 * a model error, a timeout or an unreadable answer → {@link Verdict#ERROR}; neither ever flags the reply.
 */
public final class GroundingChecker {

    private static final Logger log = LoggerFactory.getLogger(GroundingChecker.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{.*}", Pattern.DOTALL);
    static final int MAX_EVIDENCE_CHARS = 12_000;

    static final String SYSTEM_PROMPT = """
            You check whether an assistant's reply to a customer is grounded in the evidence it was given.
            The evidence is tool results and knowledge-base excerpts. Greetings, questions, offers to help,
            and statements about what the assistant will do need no evidence. Facts (numbers, dates, prices,
            names, statuses, policies, instructions) must be supported by the evidence.
            Answer with JSON only: {"grounded": true|false, "unsupported": ["<claim not supported>", ...]}""";

    public enum Verdict { GROUNDED, UNGROUNDED, SKIPPED, ERROR }

    public record Result(Verdict verdict, List<String> unsupported, TokenUsage tokenUsage, String modelName) {
        public boolean flagged() {
            return verdict == Verdict.UNGROUNDED;
        }
    }

    private final ChatModel model;
    private final Duration timeout;

    public GroundingChecker(ChatModel model, Duration timeout) {
        this.model = model;
        this.timeout = timeout;
    }

    public Result check(String reply, List<String> evidence) {
        if (reply == null || reply.isBlank() || evidence == null || evidence.stream().allMatch(e -> e == null || e.isBlank())) {
            return new Result(Verdict.SKIPPED, List.of(), null, null);
        }
        if (model == null) {
            return new Result(Verdict.ERROR, List.of(), null, null);
        }
        ChatRequest request = ChatRequest.builder()
                .messages(SystemMessage.from(SYSTEM_PROMPT), UserMessage.from(userPrompt(reply, evidence)))
                .build();
        ChatResponse response;
        try {
            response = CompletableFuture.supplyAsync(() -> model.chat(request),
                            Context.taskWrapping(ForkJoinPool.commonPool()))
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            log.warn("Grounding verifier failed; the reply passes unchecked: {}", e.toString());
            return new Result(Verdict.ERROR, List.of(), null, null);
        }
        String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
        TokenUsage usage = response == null ? null : response.tokenUsage();
        String modelName = response == null ? null : response.modelName();
        JsonNode parsed = parse(text);
        if (parsed == null || !parsed.has("grounded") || !parsed.get("grounded").isBoolean()) {
            log.warn("Grounding verifier answer is not readable; the reply passes unchecked");
            return new Result(Verdict.ERROR, List.of(), usage, modelName);
        }
        List<String> unsupported = new ArrayList<>();
        if (parsed.path("unsupported").isArray()) {
            parsed.get("unsupported").forEach(n -> {
                if (n.isTextual() && !n.asText().isBlank()) {
                    unsupported.add(n.asText());
                }
            });
        }
        return new Result(parsed.get("grounded").booleanValue() ? Verdict.GROUNDED : Verdict.UNGROUNDED,
                List.copyOf(unsupported), usage, modelName);
    }

    static String userPrompt(String reply, List<String> evidence) {
        StringBuilder sb = new StringBuilder("Evidence:\n");
        int budget = MAX_EVIDENCE_CHARS;
        int n = 1;
        for (String item : evidence) {
            if (item == null || item.isBlank() || budget <= 0) {
                continue;
            }
            String clipped = item.length() > budget ? item.substring(0, budget) : item;
            budget -= clipped.length();
            sb.append("[").append(n++).append("] ").append(clipped.strip()).append("\n");
        }
        sb.append("\nReply to check:\n").append(reply.strip());
        return sb.toString();
    }

    static JsonNode parse(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = JSON_OBJECT.matcher(text);
        if (!m.find()) {
            return null;
        }
        try {
            return JSON.readTree(m.group());
        } catch (Exception e) {
            return null;
        }
    }
}
