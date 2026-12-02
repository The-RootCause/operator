package com.platform.application.environment;

import com.platform.application.org.OrganizationSummary;
import java.util.UUID;

/** Lightweight read DTO for {@code environments} — see {@link OrganizationSummary}'s javadoc for why. */
public record EnvironmentSummary(
        UUID id,
        UUID projectId,
        String name,
        String branchName,
        boolean isDefault,
        boolean isProtected,
        String writeMode,
        String headCommitSha,
        UUID mainAgentId,
        /** The environment this one was forked from, or null (lets the UI only preview mergeable pairs). */
        UUID forkedFromEnvironmentId) {
}
