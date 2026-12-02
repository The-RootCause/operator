package com.platform.application.skill;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** API shapes of the skills library (docs/skills.md). */
public final class SkillViews {

    private SkillViews() {
    }

    public record SkillSummary(UUID id, UUID environmentId, String slug, String name, String description,
                               List<String> allowedTools, List<String> referenceNames, String filePath,
                               String sourceCommitSha, String sourceBlobSha, String syncStatus, String pendingPrUrl,
                               Instant updatedAt) {
    }

    public record SkillReference(String name, String content) {
    }

    public record SkillDetail(UUID id, UUID environmentId, String slug, String name, String description,
                              List<String> allowedTools, List<String> referenceNames, String filePath,
                              String sourceCommitSha, String sourceBlobSha, String syncStatus, String pendingPrUrl,
                              Instant updatedAt, String body, Map<String, Object> frontmatter, List<SkillReference> references) {
    }

    /**
     * Create / change body. {@code slug} is required on create and immutable afterwards (omit it or
     * send the same value); {@code frontmatter} holds extra frontmatter keys, kept as written.
     */
    public record SkillWriteRequest(String slug, String name, String description, String body, List<String> allowedTools,
                                    Map<String, Object> frontmatter, List<SkillReference> references) {
    }

    public record SkillIssue(String path, String message) {
    }

    /** {@code POST .../skills/validate}: whether the skill is valid, every issue, and the parsed/normalized skill. */
    public record ValidationResult(boolean valid, List<SkillIssue> errors, SkillWriteRequest skill) {
    }

    /** An agent that references a skill but lacks tools its {@code allowed-tools} names. */
    public record ToolGap(UUID agentId, String agentSlug, String agentName, List<String> missingTools) {
    }

    /** One entry of an agent's resolved {@code runtime.skills}. */
    public record AgentSkillView(String ref, String slug, String name, String description, String source, boolean found,
                                 List<String> missingTools) {
    }
}
