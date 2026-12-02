package com.platform.langchain4j.retrieval;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Contextual query rewrite for retrieval: on a (cheap) chat model, turns the latest user message
 * plus the last {@code maxTurns} turns into one standalone search query ("what about pricing for
 * that?" → "pricing of the premium support plan"). Building block for the agent-level
 * {@code runtime.retrieval.queryTransform} option; it is not wired into any agent by itself.
 *
 * <p><b>Fails open</b>: no history (nothing to resolve), a model error, a blank answer or an answer
 * longer than {@value #MAX_QUERY_CHARS} chars all return the original query unchanged, so a
 * misbehaving rewrite model can never make retrieval worse than no rewrite.
 */
public final class ContextualQueryTransformer implements QueryTransformer {

    private static final Logger log = LoggerFactory.getLogger(ContextualQueryTransformer.class);
    static final int MAX_QUERY_CHARS = 500;
    private static final int MAX_MESSAGE_CHARS = 600;

    static final String SYSTEM_PROMPT = """
            Rewrite the user's latest message into one standalone search query for a knowledge base. \
            Resolve pronouns and references using the conversation. Keep the user's language. Do not \
            answer the question. Reply with the query only, no quotes, no explanation.""";

    private final ChatModel model;
    private final int maxTurns;

    public ContextualQueryTransformer(ChatModel model, int maxTurns) {
        this.model = model;
        this.maxTurns = Math.max(1, maxTurns);
    }

    @Override
    public Collection<Query> transform(Query query) {
        List<ChatMessage> history = query.metadata() == null || query.metadata().chatMemory() == null
                ? List.of() : query.metadata().chatMemory();
        return List.of(rewrite(query, history));
    }

    /** The rewrite of {@code query} against {@code history} (oldest first); the original on any failure. */
    public Query rewrite(Query query, List<ChatMessage> history) {
        String transcript = transcript(history, query.text());
        if (transcript.isEmpty()) {
            return query;
        }
        try {
            ChatResponse response = model.chat(SystemMessage.from(SYSTEM_PROMPT),
                    UserMessage.from("Conversation:\n" + transcript + "\nLatest message: " + query.text()));
            String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
            String cleaned = clean(text);
            if (cleaned == null) {
                return query;
            }
            return query.metadata() == null ? Query.from(cleaned) : Query.from(cleaned, query.metadata());
        } catch (RuntimeException e) {
            log.warn("Query rewrite failed — searching with the original query: {}", e.toString());
            return query;
        }
    }

    /** First line, quotes stripped; null when blank or too long. */
    static String clean(String text) {
        if (text == null) {
            return null;
        }
        String line = text.strip().lines().filter(l -> !l.isBlank()).findFirst().orElse("").strip();
        if (line.length() >= 2 && (line.startsWith("\"") && line.endsWith("\"") || line.startsWith("'") && line.endsWith("'"))) {
            line = line.substring(1, line.length() - 1).strip();
        }
        if (line.isEmpty() || line.length() > MAX_QUERY_CHARS) {
            return null;
        }
        return line;
    }

    /** The last {@code maxTurns} user/assistant turns before the latest message; empty when there are none. */
    String transcript(List<ChatMessage> history, String latest) {
        List<String> lines = new ArrayList<>();
        for (ChatMessage m : history) {
            if (m instanceof UserMessage u && u.hasSingleText()) {
                lines.add("User: " + shorten(u.singleText()));
            } else if (m instanceof AiMessage a && a.text() != null && !a.text().isBlank()) {
                lines.add("Assistant: " + shorten(a.text()));
            }
        }
        // The latest user message is usually already the last memory entry: don't repeat it.
        if (!lines.isEmpty() && lines.get(lines.size() - 1).equals("User: " + shorten(latest))) {
            lines.remove(lines.size() - 1);
        }
        int keep = maxTurns * 2;
        List<String> tail = lines.size() > keep ? lines.subList(lines.size() - keep, lines.size()) : lines;
        return tail.isEmpty() ? "" : String.join("\n", tail) + "\n";
    }

    private static String shorten(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > MAX_MESSAGE_CHARS ? t.substring(0, MAX_MESSAGE_CHARS) + "…" : t;
    }
}
