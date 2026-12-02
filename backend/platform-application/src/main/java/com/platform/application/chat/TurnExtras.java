package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.data.message.Content;

import java.util.List;

/**
 * Optional per-turn additions for {@link ChatExecutionService#streamTurn(java.util.UUID, String, TurnExtras)}
 * — used by the V4 runtime's {@code file} action.
 *
 * @param modelText       the text the model sees for this turn instead of the persisted user message
 *                        (e.g. the user's text plus extracted attachment text); {@code null} = the
 *                        user message itself. Stored as {@code metadata.modelInput} on the user
 *                        message so later turns' chat memory still carries it.
 * @param contents        extra user-message contents (LangChain4j {@code ImageContent}); empty = text only
 * @param messageMetadata merged into the persisted user message's {@code metadata}
 *                        (e.g. {@code {"attachments": [...]}}); may be {@code null}
 */
public record TurnExtras(String modelText, List<Content> contents, JsonNode messageMetadata) {

    public static final TurnExtras NONE = new TurnExtras(null, List.of(), null);

    public TurnExtras {
        contents = contents == null ? List.of() : List.copyOf(contents);
    }
}
