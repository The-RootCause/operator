package com.platform.sync;

/** {@code project.yaml}: environment-level settings — {@code main_agent} is the main agent's slug. */
public record ParsedProjectSettings(
        String id,
        String filePath,
        String blobSha,
        String mainAgent
) implements ParsedEntity {
}
