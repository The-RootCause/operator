package com.platform.langchain4j.prompt;

/**
 * One rendered block of a system prompt.
 *
 * @param key             stable identifier ({@code instructions}, {@code shared_instructions},
 *                        {@code guardrails}, or a caller-supplied key such as {@code routing})
 * @param text            the rendered text (never blank — empty sections are dropped)
 * @param perConversation {@code true} when the text can differ between conversations of the same agent
 *                        (it references {@code state}/{@code input}/{@code system}, or is a
 *                        conversation-specific section such as a transfer note); {@code false} when it
 *                        depends only on the agent definition and environment variables
 */
public record PromptSection(String key, String text, boolean perConversation) {
}
