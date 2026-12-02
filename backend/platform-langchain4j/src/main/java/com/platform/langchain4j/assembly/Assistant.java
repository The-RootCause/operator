package com.platform.langchain4j.assembly;

import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * The single AiServices-target interface {@link AgentAssembler} builds a proxy for. Real streaming
 * (not a synchronous-chat fallback) is available: {@code TokenStream} still exists on the
 * {@code langchain4j:1.20.0} jar this build resolves (see the root {@code build.gradle.kts}
 * comment for the current BOM pin), so {@link AgentAssembler} wires a {@code StreamingChatModel}
 * and this method streams tokens/tool-execution/completion events to the caller instead of falling
 * back to a plain {@code String chat(String)}.
 */
public interface Assistant {

    TokenStream chat(String userMessage);

    /**
     * Multimodal turn: one user message made of {@code contents} — a {@code TextContent} with the
     * text first, then e.g. {@code ImageContent} for a V4 {@code file} action on a vision-capable
     * model. In 1.20.0's {@code DefaultAiServices.addContentsToUserMessage} only a
     * {@code @UserMessage}-annotated {@code Content}/{@code List<Content>} parameter becomes message
     * contents (an un-annotated one is ignored, and a second {@code @UserMessage} String is an
     * error), so callers pass the text inside the list. Use {@link Multimodal#chat} to build it.
     */
    TokenStream chatWithContents(@UserMessage List<Content> contents);

    /** Helper for {@link #chatWithContents}: text first, then the extra contents. */
    final class Multimodal {
        private Multimodal() {
        }

        public static TokenStream chat(Assistant assistant, String text, List<Content> extra) {
            List<Content> all = new ArrayList<>();
            all.add(TextContent.from(text == null || text.isEmpty() ? " " : text));
            all.addAll(extra);
            return assistant.chatWithContents(all);
        }
    }
}
