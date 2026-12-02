package com.platform.sync.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.GitProvider;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Maps Gitea and GitLab push webhook payloads onto the provider-neutral {@link PushEvent}.
 *
 * <ul>
 *   <li><b>Gitea</b> (GitHub-shaped): {@code repository.owner.login} (or {@code .username}),
 *   {@code repository.name}, {@code ref}, {@code before}, {@code after}, {@code commits[]} with
 *   {@code added/modified/removed}, {@code total_commits}, {@code head_commit.message}.</li>
 *   <li><b>GitLab</b>: {@code project.path_with_namespace} ({@code group/sub/repo}: owner is
 *   everything before the last {@code /}, which is how {@code GitLabProviderAdapter} addresses a
 *   project from {@code owner + "/" + name}), {@code ref}, {@code before}, {@code after},
 *   {@code commits[]} (GitLab caps it at 20) with {@code added/modified/removed},
 *   {@code total_commits_count}.</li>
 * </ul>
 *
 * <p>A payload's file list is only trusted when it is complete (commit count matches the total and
 * every commit carries its file arrays); otherwise {@link PushEvent#payloadChangedFiles()} is null
 * and {@link BranchSyncCoordinator} asks the provider's compare API instead.
 */
public final class ProviderPushPayloads {

    /** Repo identity as named in a not-yet-verified payload; only ever used as a lookup key. */
    public record RepoIdentity(String owner, String name) {
    }

    private ProviderPushPayloads() {
    }

    public static Optional<RepoIdentity> giteaRepo(JsonNode root) {
        JsonNode repository = root.path("repository");
        String owner = text(repository.path("owner"), "login");
        if (owner == null || owner.isBlank()) {
            owner = text(repository.path("owner"), "username");
        }
        String name = text(repository, "name");
        if ((owner == null || owner.isBlank() || name == null || name.isBlank())) {
            return splitPath(text(repository, "full_name"));
        }
        return Optional.of(new RepoIdentity(owner, name));
    }

    public static Optional<RepoIdentity> gitLabRepo(JsonNode root) {
        return splitPath(text(root.path("project"), "path_with_namespace"));
    }

    /** Empty for a non-branch ref (tag push) or a payload without a repo identity. */
    public static Optional<PushEvent> giteaPush(JsonNode root) {
        return giteaRepo(root).flatMap(repo -> toEvent(GitProvider.GITEA, repo, root,
                root.path("total_commits"), text(root.path("head_commit"), "message")));
    }

    /** Empty for a non-branch ref (tag push) or a payload without a repo identity. */
    public static Optional<PushEvent> gitLabPush(JsonNode root) {
        String after = text(root, "after");
        String headMessage = null;
        for (JsonNode commit : root.path("commits")) {
            if (after != null && after.equals(text(commit, "id"))) {
                headMessage = text(commit, "message");
            }
        }
        String message = headMessage;
        return gitLabRepo(root).flatMap(repo -> toEvent(GitProvider.GITLAB, repo, root,
                root.path("total_commits_count"), message));
    }

    private static Optional<PushEvent> toEvent(GitProvider provider, RepoIdentity repo, JsonNode root,
                                               JsonNode totalCommits, String headCommitMessage) {
        String ref = text(root, "ref");
        if (ref == null || !ref.startsWith(PushEvent.REF_PREFIX)) {
            return Optional.empty();
        }
        String after = text(root, "after");
        return Optional.of(new PushEvent(
                provider,
                repo.owner(),
                repo.name(),
                ref,
                ref.substring(PushEvent.REF_PREFIX.length()),
                text(root, "before"),
                after,
                PushEvent.isZeroSha(after),
                root.path("created").asBoolean(false),
                headCommitMessage,
                completeChangedFiles(root.path("commits"), totalCommits)));
    }

    /** Union of every commit's added/modified/removed paths, or null if the list is incomplete. */
    static List<String> completeChangedFiles(JsonNode commits, JsonNode totalCommits) {
        if (!commits.isArray() || commits.isEmpty()) {
            return null;
        }
        if (totalCommits.canConvertToInt() && totalCommits.asInt() > commits.size()) {
            return null; // truncated commit list
        }
        Set<String> paths = new LinkedHashSet<>();
        for (JsonNode commit : commits) {
            boolean hasAny = false;
            for (String field : List.of("added", "modified", "removed")) {
                JsonNode list = commit.path(field);
                if (list.isArray()) {
                    hasAny = true;
                    list.forEach(p -> paths.add(p.asText()));
                }
            }
            if (!hasAny) {
                return null; // this provider version doesn't list files per commit
            }
        }
        return new ArrayList<>(paths);
    }

    private static Optional<RepoIdentity> splitPath(String fullPath) {
        if (fullPath == null) {
            return Optional.empty();
        }
        int slash = fullPath.lastIndexOf('/');
        if (slash <= 0 || slash == fullPath.length() - 1) {
            return Optional.empty();
        }
        return Optional.of(new RepoIdentity(fullPath.substring(0, slash), fullPath.substring(slash + 1)));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
