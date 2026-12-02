package com.platform.langchain4j.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LLM listwise re-ranker ({@code retrieval.llmRerankModelConfigId}): one chat call sees the query and
 * every candidate (numbered, each truncated to {@value #MAX_PASSAGE_CHARS} chars) and answers
 * {@code {"ranking": [3, 1, 2]}} — passage numbers, most relevant first, irrelevant ones left out.
 * Scores are derived from the position: rank {@code r} of {@code n} → {@code 1 - r / n} (so the best
 * is 1.0, in {@code 0..1} like every other normalised relevance); passages the model omitted get 0.
 *
 * <p><b>Fails open</b>: a model error or an unparseable answer keeps the input order (scores
 * {@code 1 - i / n}), so a misbehaving LLM never drops or reorders retrieval worse than no
 * re-ranking at all. Implements LangChain4j's {@link ScoringModel}, the platform's re-ranker SPI, so
 * it plugs into the same {@code ReRankingContentAggregator} path as connection re-rankers.
 */
public final class LlmListwiseScoringModel implements ScoringModel {

    private static final Logger log = LoggerFactory.getLogger(LlmListwiseScoringModel.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final int MAX_PASSAGE_CHARS = 1200;

    static final String SYSTEM_PROMPT = """
            You rank search results. Given a question and numbered passages, order the passages by how \
            useful they are for answering the question, most useful first. Leave out passages that are \
            not relevant at all. Reply with JSON only, exactly: {"ranking": [<passage numbers>]}""";

    private final ChatModel model;
    private final String label;

    public LlmListwiseScoringModel(ChatModel model, String label) {
        this.model = model;
        this.label = label;
    }

    @Override
    public Response<List<Double>> scoreAll(List<TextSegment> segments, String query) {
        int n = segments.size();
        if (n == 0) {
            return Response.from(List.of());
        }
        String answer;
        try {
            ChatResponse response = model.chat(SystemMessage.from(SYSTEM_PROMPT), UserMessage.from(prompt(query, segments)));
            answer = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
        } catch (RuntimeException e) {
            log.warn("LLM re-ranker '{}' failed — keeping retrieval order: {}", label, e.toString());
            return Response.from(positional(n));
        }
        Optional<List<Integer>> ranking = parseRanking(answer, n);
        if (ranking.isEmpty()) {
            log.warn("LLM re-ranker '{}' returned an unreadable ranking — keeping retrieval order", label);
            return Response.from(positional(n));
        }
        return Response.from(scores(ranking.get(), n));
    }

    static String prompt(String query, List<TextSegment> segments) {
        StringBuilder sb = new StringBuilder("Question: ").append(query == null ? "" : query.trim()).append("\n\nPassages:\n");
        for (int i = 0; i < segments.size(); i++) {
            String text = segments.get(i).text() == null ? "" : segments.get(i).text().replaceAll("\\s+", " ").trim();
            if (text.length() > MAX_PASSAGE_CHARS) {
                text = text.substring(0, MAX_PASSAGE_CHARS) + "…";
            }
            sb.append('[').append(i + 1).append("] ").append(text).append('\n');
        }
        return sb.toString();
    }

    /** Input order: {@code 1 - i / n}. */
    static List<Double> positional(int n) {
        List<Double> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(1.0 - (double) i / n);
        }
        return out;
    }

    /** {@code ranking} holds 0-based indexes, most relevant first; unlisted indexes score 0. */
    static List<Double> scores(List<Integer> ranking, int n) {
        Double[] out = new Double[n];
        for (int r = 0; r < ranking.size(); r++) {
            out[ranking.get(r)] = 1.0 - (double) r / n;
        }
        List<Double> list = new ArrayList<>(n);
        for (Double d : out) {
            list.add(d == null ? 0.0 : d);
        }
        return list;
    }

    private static final Pattern JSON_OBJECT = Pattern.compile("\\{[\\s\\S]*}");
    private static final Pattern JSON_ARRAY = Pattern.compile("\\[[\\s\\S]*?]");

    /**
     * Accepts {@code {"ranking": [..]}} (also inside a code fence / prose) or a bare array, with
     * 1-based passage numbers as numbers or strings like {@code "[3]"}. Out-of-range and duplicate
     * entries are ignored; empty when nothing usable is found. Returns 0-based indexes.
     */
    static Optional<List<Integer>> parseRanking(String answer, int n) {
        if (answer == null || answer.isBlank()) {
            return Optional.empty();
        }
        JsonNode array = null;
        Matcher object = JSON_OBJECT.matcher(answer);
        if (object.find()) {
            try {
                JsonNode node = MAPPER.readTree(object.group());
                JsonNode r = node.get("ranking");
                if (r != null && r.isArray()) {
                    array = r;
                }
            } catch (Exception ignored) {
                // fall through to the bare-array form
            }
        }
        if (array == null) {
            Matcher bare = JSON_ARRAY.matcher(answer);
            if (bare.find()) {
                try {
                    JsonNode node = MAPPER.readTree(bare.group());
                    if (node.isArray()) {
                        array = node;
                    }
                } catch (Exception ignored) {
                    return Optional.empty();
                }
            }
        }
        if (array == null) {
            return Optional.empty();
        }
        Set<Integer> seen = new LinkedHashSet<>();
        for (JsonNode item : array) {
            Integer number = null;
            if (item.isIntegralNumber()) {
                number = item.asInt();
            } else if (item.isTextual()) {
                String digits = item.asText().replaceAll("[^0-9]", "");
                if (!digits.isEmpty() && digits.length() < 6) {
                    number = Integer.parseInt(digits);
                }
            }
            if (number != null && number >= 1 && number <= n) {
                seen.add(number - 1);
            }
        }
        // An explicit empty ranking ("nothing is relevant") is a valid answer.
        if (seen.isEmpty() && array.size() > 0) {
            return Optional.empty();
        }
        return Optional.of(new ArrayList<>(seen));
    }
}
