package com.platform.sync.webhook;

import com.platform.domain.GitProvider;

import java.util.List;

/**
 * The provider-neutral fields the branch-sync path needs out of a push webhook payload (GitHub,
 * Gitea or GitLab — each provider's parser maps its own payload shape onto this record).
 *
 * @param provider             which git host sent the push
 * @param repoOwner            repo owner/namespace (GitHub/Gitea {@code repository.owner.login},
 *                             GitLab {@code project.path_with_namespace} minus the last segment)
 * @param repoName             repo name (last path segment)
 * @param ref                  the full ref, e.g. {@code refs/heads/main}
 * @param branch               {@code ref} with the {@code refs/heads/} prefix stripped
 * @param beforeSha            {@code before} — the all-zero sha for a newly created branch
 * @param afterSha             {@code after} — the all-zero sha when the branch was deleted
 * @param deleted              true if this push deleted the branch
 * @param created              true if the payload explicitly says this push created the branch
 *                             (GitHub's {@code created}; Gitea/GitLab signal it only through the
 *                             all-zero {@code before}, see {@link #isInitialPush()})
 * @param headCommitMessage    the head commit's message from the payload, if present (used to parse
 *                             this platform's correlation trailer); null if unknown
 * @param payloadChangedFiles  every file path the payload itself lists as added/modified/removed,
 *                             when the payload's commit list is complete; null means "not known
 *                             from the payload, ask the provider's compare API"
 */
public record PushEvent(
        GitProvider provider,
        String repoOwner,
        String repoName,
        String ref,
        String branch,
        String beforeSha,
        String afterSha,
        boolean deleted,
        boolean created,
        String headCommitMessage,
        List<String> payloadChangedFiles
) {
    public static final String ZERO_SHA = "0000000000000000000000000000000000000000";

    public static final String REF_PREFIX = "refs/heads/";

    /** The first push of a brand-new branch: {@code created}, or an all-zero/absent {@code before}. */
    public boolean isInitialPush() {
        return created || isZeroSha(beforeSha);
    }

    /** True when {@code sha} is null/blank or git's all-zero "no commit" sha. */
    public static boolean isZeroSha(String sha) {
        return sha == null || sha.isBlank() || sha.chars().allMatch(c -> c == '0');
    }
}
