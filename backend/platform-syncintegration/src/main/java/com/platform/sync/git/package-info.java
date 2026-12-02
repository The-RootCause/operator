/**
 * Provider-neutral git hosting port ({@link com.platform.sync.git.GitProviderPort}) and its DTOs,
 * implemented by {@code platform-github-sync}, {@code platform-gitlab-sync} and
 * {@code platform-gitea-sync}, selected per project via
 * {@link com.platform.sync.git.GitProviderRegistry}. Sibling seam to the top-level
 * {@code com.platform.sync} package's backend&harr;github-sync interfaces, but this one's seam is
 * git-write-orchestrator&harr;provider-adapter.
 */
package com.platform.sync.git;
