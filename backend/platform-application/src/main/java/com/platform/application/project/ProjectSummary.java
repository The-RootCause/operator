package com.platform.application.project;

import com.platform.application.org.OrganizationSummary;
import com.platform.domain.GitProvider;

import java.util.UUID;

/**
 * Lightweight read DTO for {@code projects} — see {@link OrganizationSummary}'s javadoc for why.
 *
 * @param gitProvider     which git host this project's repo lives on — see {@link GitProvider}.
 *                        Additive field (existing consumers ignore unknown JSON keys); the
 *                        {@code githubRepoOwner}/{@code githubRepoName} fields below are reused
 *                        as-is for GitLab/Gitea projects too — see {@code V1__init.sql}'s comment
 *                        on the {@code projects} table for why they weren't renamed.
 * @param gitRepoBaseUrl  web URL of the repository ({@code <host>/<owner>/<name>}, self-hosted hosts
 *                        included); null when gitless — see {@code GitHostUrls}
 * @param gitHostBaseUrl  web root of the git host, e.g. {@code https://git.example.test}; null when gitless
 */
public record ProjectSummary(
        UUID id,
        UUID organizationId,
        String name,
        String slug,
        GitProvider gitProvider,
        String githubRepoOwner,
        String githubRepoName,
        Long githubInstallationId,
        String gitRepoBaseUrl,
        String gitHostBaseUrl) {
}
