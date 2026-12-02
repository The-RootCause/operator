package com.platform.application.merge;

import java.util.List;

/**
 * Wire-friendly mirror of {@code EnvironmentMergeService.MergePreview}
 * (platform-github-sync). Redefined here rather than exposed directly because platform-api
 * deliberately depends only on platform-domain + platform-application, never
 * platform-github-sync ({@code platform-api/build.gradle.kts}: "controllers stay thin and
 * framework-integration concerns stay in one place").
 *
 * @param entries gitless merges only: per-entity detail of what the merge will do (field-level
 *                changes and conflicts, relations included). {@code null} for the git path, which
 *                only knows changed file paths.
 */
public record MergePreviewResult(
        int aheadBy,
        int behindBy,
        boolean diverged,
        boolean autoMergeable,
        List<String> changedFiles,
        List<MergePreviewEntry> entries) {
}
