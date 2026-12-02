package com.platform.sync.git;

/**
 * A provider-neutral "which repository" pointer: an owner/namespace and a repo name, with no
 * assumption baked in about whether the provider addresses repos by owner/name path (GitHub,
 * Gitea) or by numeric/URL-encoded project id (GitLab — {@code GitLabProviderAdapter} does the
 * {@code owner%2Fname} encoding itself). Branch/path/commit are deliberately not part of this
 * type (unlike {@link com.platform.domain.GitRef}) — each {@link GitProviderPort} method takes
 * those as separate parameters since different calls vary them independently.
 */
public record GitRepoRef(String owner, String name) {
}
