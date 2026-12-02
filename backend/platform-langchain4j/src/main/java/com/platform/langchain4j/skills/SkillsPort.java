package com.platform.langchain4j.skills;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What the skills runtime needs from the platform (implemented in {@code platform-application}
 * against the {@code skills} index and {@code conversation_loaded_skills}): library skills by slug,
 * and which skills a conversation has already loaded (chat memory keeps only user/assistant text,
 * so an activation's tool result doesn't survive to the next turn — the instructions are re-attached
 * to the system prompt instead).
 */
public interface SkillsPort {

    /** The library skills of {@code environmentId} named by {@code slugs} that exist (unknown slugs are skipped). */
    List<ResolvedSkill> resolve(UUID environmentId, List<String> slugs);

    /** Names of the skills {@code conversationId} has loaded, in load order; empty for a null id. */
    Set<String> loadedSkills(UUID conversationId);

    /** Records that {@code conversationId} loaded {@code skillName} (idempotent). */
    void markLoaded(UUID conversationId, String skillName);

    /**
     * One skill ready for the runtime.
     *
     * @param name         the name the model activates it by (a library skill's slug)
     * @param references   reference file name → content (read with {@code read_skill_resource})
     * @param allowedTools tool slugs the skill names
     */
    record ResolvedSkill(String name, String description, String content, Map<String, String> references,
                         List<String> allowedTools) {

        public ResolvedSkill {
            references = references == null ? Map.of() : Map.copyOf(references);
            allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools);
        }
    }
}
