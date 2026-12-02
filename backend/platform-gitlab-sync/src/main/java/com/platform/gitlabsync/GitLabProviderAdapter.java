package com.platform.gitlabsync;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.platform.domain.GitProvider;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitRepoRef;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GitProviderPort} implementation for GitLab, talking to its real REST API v4
 * (https://docs.gitlab.com/ee/api/) via a plain Spring {@link RestClient} — deliberately no GitLab
 * SDK dependency, matching this seam's whole point (see {@link GitProviderPort}'s javadoc).
 *
 * <p><b>Project addressing</b>: every call URL-encodes {@code repo.owner() + "/" + repo.name()}
 * (e.g. {@code acme/widgets} &rarr; {@code acme%2Fwidgets}) as the {@code :id} path segment, per
 * GitLab's documented "namespaced path" project addressing — never the numeric project id.
 *
 * <p><b>Auth</b>: a single {@code PRIVATE-TOKEN: <token>} header (a personal or project access
 * token), set once as a default header on the underlying {@link RestClient}.
 *
 * <p><b>Two real GitLab API limitations this adapter works around, both documented again inline
 * at their call sites</b>:
 * <ul>
 *   <li>The Repository Files API has no blob-sha compare-and-swap parameter on update (unlike
 *   GitHub's Contents API {@code sha}). The closest equivalent is {@code last_commit_id}, which
 *   this adapter fetches fresh immediately before a {@code PUT} and passes through as a
 *   best-effort, provider-side check on top of (not a replacement for) {@code GitWriteService}'s
 *   own {@code getFileContent}-then-compare immediately before calling this port.
 *   <li>Neither the create/update Repository Files response nor the multi-action Commits API
 *   response includes a new blob sha or (for the Files API) even a commit sha directly. Getting
 *   both back after {@link #writeFileDirect} costs two extra GET calls (branch tip, then the file
 *   again) — a real GitLab API shape, not a shortcut taken here.
 * </ul>
 *
 * <p><b>Wiring</b>: this class is plain and framework-free by convention (no
 * {@code @Component}/{@code @Service}), matching {@code platform-github-sync}'s
 * {@code GitHubProviderAdapter} — bean wiring happens in {@code platform-application}. The
 * constructor builds its own {@link RestClient} from a caller-supplied {@link RestClient.Builder}
 * so callers (production wiring, or a test binding a {@code MockRestServiceServer}) control the
 * underlying {@link org.springframework.http.client.ClientHttpRequestFactory}; the simpler
 * {@code (baseUrl, token)} constructor is the one production wiring should use — it starts from a
 * fresh {@link RestClient#builder()}.
 */
public class GitLabProviderAdapter implements GitProviderPort {

    private final RestClient restClient;
    private final String baseUrl;

    /** Production entry point: builds its own {@link RestClient} from scratch. */
    public GitLabProviderAdapter(String baseUrl, String token) {
        this(baseUrl, token, RestClient.builder());
    }

    /**
     * Visible for testing: accepts a caller-supplied {@link RestClient.Builder} (e.g. one already
     * bound to a {@code MockRestServiceServer}) so exact outgoing requests can be asserted without
     * a real network call.
     */
    GitLabProviderAdapter(String baseUrl, String token, RestClient.Builder builder) {
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.restClient = builder.defaultHeader("PRIVATE-TOKEN", token).build();
    }

    @Override
    public GitProvider provider() {
        return GitProvider.GITLAB;
    }

    @Override
    public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
        FileResponse response = fetchFileOrNull(repo, path, branch);
        if (response == null) {
            return Optional.empty();
        }
        return Optional.of(new GitFileContent(decodeBase64(response.content()), response.blobId()));
    }

    /**
     * GitLab's Repository Tree API ({@code GET .../repository/tree?ref=&recursive=true}). Only
     * {@code blob}-type entries are real files ({@code tree} entries are subdirectories, already
     * implied by each blob's own full {@code path}). Requests the max page size (100, GitLab's own
     * ceiling for this endpoint) in one call rather than following {@code Link}-header pagination —
     * adequate for this port's actual callers (a resync of a project's tracked config files, a
     * small, bounded set), not a general-purpose unbounded tree walker; a repo with more than 100
     * total files would need real pagination added here first.
     */
    @Override
    public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
        URI uri = URI.create(baseUrl + "/api/v4/projects/" + projectPath(repo)
                + "/repository/tree?ref=" + encode(branch) + "&recursive=true&per_page=100");
        try {
            List<TreeEntry> entries = restClient.get().uri(uri).retrieve().body(new ParameterizedTypeReference<List<TreeEntry>>() { });
            if (entries == null) {
                return List.of();
            }
            List<String> paths = new ArrayList<>();
            for (TreeEntry entry : entries) {
                if ("blob".equals(entry.type())) {
                    paths.add(entry.path());
                }
            }
            return paths;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return List.of();
            }
            throw wrap("list tracked files@" + branch, repo, e);
        } catch (ResourceAccessException e) {
            throw wrap("list tracked files@" + branch, repo, e);
        }
    }

    @Override
    public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                            String baseContentSha, String commitMessage) {
        if (baseContentSha == null) {
            createFile(repo, path, branch, content, commitMessage);
        } else {
            // See class javadoc: last_commit_id is GitLab's own optimistic-concurrency knob for
            // this endpoint, best-effort on top of GitWriteService's own compare-before-write.
            FileResponse before = fetchFileOrNull(repo, path, branch);
            String lastCommitId = before == null ? null : before.lastCommitId();
            updateFile(repo, path, branch, content, commitMessage, lastCommitId);
        }
        // See class javadoc: GitLab's create/update file response is {"file_path":...,
        // "branch":...} only — no commit sha, no new blob id. Two extra GETs recover both: the
        // branch's tip commit (new commit sha) and a fresh file read (new blob_id). The branch was
        // just written to above, so it unquestionably exists — orElseThrow rather than silently
        // tolerating "missing" here would be a real bug masked as a null.
        String newCommitSha = branchTipCommitSha(repo, branch)
                .orElseThrow(() -> new GitProviderException("Branch " + branch + " vanished immediately after being written to on "
                        + repo.owner() + "/" + repo.name()));
        FileResponse after = fetchFileOrNull(repo, path, branch);
        String newBlobId = after == null ? null : after.blobId();
        return new GitCommitResult(newCommitSha, newBlobId);
    }

    @Override
    public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
        URI uri = URI.create(baseUrl + "/api/v4/projects/" + projectPath(repo) + "/repository/branches");
        Map<String, Object> body = Map.of("branch", newBranch, "ref", fromBranch);
        try {
            BranchResponse response = restClient.post().uri(uri).body(body).retrieve().body(BranchResponse.class);
            if (response == null || response.commit() == null) {
                throw new GitProviderException("GitLab create-branch response for " + newBranch
                        + " on " + repo.owner() + "/" + repo.name() + " had no commit tip");
            }
            return response.commit().id();
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap("create branch " + newBranch + " from " + fromBranch, repo, e);
        }
    }

    @Override
    public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                               String baseContentSha, String commitMessage) {
        URI uri = URI.create(baseUrl + "/api/v4/projects/" + projectPath(repo) + "/repository/commits");
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("action", baseContentSha == null ? "create" : "update");
        action.put("file_path", path);
        action.put("content", content);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("branch", branch);
        body.put("commit_message", commitMessage);
        body.put("actions", List.of(action));
        try {
            CommitResponse response = restClient.post().uri(uri).body(body).retrieve().body(CommitResponse.class);
            String commitSha = response == null ? null : response.id();
            // GitLab's multi-action Commits API response doesn't include the written file's new
            // blob id, same tradeoff GitHubProviderAdapter.commitFileToBranch documents for its
            // own Git-Data-API commit call: GitWriteService's pull/merge-request path never reads
            // GitCommitResult.contentSha() from this call (only GitChangeRequestRef, built
            // afterward, matters there), so null is a correct "not applicable" rather than an
            // extra GET for a value nobody reads.
            return new GitCommitResult(commitSha, null);
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap("commit " + path + " to branch " + branch, repo, e);
        }
    }

    @Override
    public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                  String title, String description) {
        URI uri = URI.create(baseUrl + "/api/v4/projects/" + projectPath(repo) + "/merge_requests");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source_branch", sourceBranch);
        body.put("target_branch", targetBranch);
        body.put("title", title);
        body.put("description", description);
        try {
            MergeRequestResponse response = restClient.post().uri(uri).body(body).retrieve().body(MergeRequestResponse.class);
            if (response == null) {
                throw new GitProviderException("GitLab merge-request create " + sourceBranch + " -> " + targetBranch
                        + " on " + repo.owner() + "/" + repo.name() + " returned no body");
            }
            // GitLab's project-scoped "iid" (not its global "id") is the human-facing MR number,
            // the exact equivalent of GitHub's PR number — see GitChangeRequestRef's javadoc.
            return new GitChangeRequestRef(String.valueOf(response.iid()), response.webUrl(), sourceBranch);
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap("open merge request " + sourceBranch + " -> " + targetBranch, repo, e);
        }
    }

    @Override
    public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
        // GitLab's Repository Files delete (DELETE .../repository/files/:file_path) takes
        // branch/commit_message in the body and returns no content at all (204) — same
        // no-commit-sha-in-the-response gap writeFileDirect documents, recovered the same way:
        // a follow-up GET of the branch tip.
        URI uri = URI.create(fileEndpoint(repo, path));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("branch", branch);
        body.put("commit_message", commitMessage);
        try {
            restClient.method(HttpMethod.DELETE).uri(uri).body(body).retrieve().toBodilessEntity();
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap("delete file " + path, repo, e);
        }
        String newCommitSha = branchTipCommitSha(repo, branch)
                .orElseThrow(() -> new GitProviderException("Branch " + branch + " vanished immediately after a file was deleted from it on "
                        + repo.owner() + "/" + repo.name()));
        return new GitCommitResult(newCommitSha, null);
    }

    /** Delegates to the same branch-tip lookup {@link #writeFileDirect}/{@link #deleteFile} already use internally to recover a commit sha GitLab's write responses don't include. */
    @Override
    public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
        return branchTipCommitSha(repo, branch);
    }

    /**
     * <b>Not implemented — a forced compile-time stub, not a real GitLab capability.</b> The
     * environment-merge Phase 0 task that added {@link GitProviderPort#compareRefs} to the
     * interface deliberately left GitLab untouched (its adapter has never been live-verified
     * against a real GitLab instance — see this module's {@code CLAUDE.md}), but {@code
     * compareRefs} is a plain interface method, not a {@code default} one, so every implementer
     * must provide a body for the module to compile at all. Throws rather than guessing at GitLab's
     * real Compare API (`GET /projects/:id/repository/compare`) response shape without verifying it
     * live, the same discipline this adapter's other methods follow. {@code
     * EnvironmentMergeQueryService.requireGitBackedProject} excludes {@link GitProvider#GITLAB}
     * from the merge feature entirely, so this is never actually reachable in production.
     */
    @Override
    public GitProviderPort.GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
        throw new UnsupportedOperationException(
                "GitLabProviderAdapter.compareRefs is not implemented — GitLab is out of scope for "
                        + "the environment-merge feature today (unverified against a real GitLab instance).");
    }

    /**
     * <b>Not implemented — a forced compile-time stub, not a real GitLab capability.</b> Same
     * discipline as {@link #compareRefs}: {@code SyncConflictService.detail}'s GitHub-or-Gitea
     * guard excludes {@link GitProvider#GITLAB} from the sync-conflict-detail feature entirely, so
     * this is never actually reachable in production — added only because {@code getBlobContent} is
     * a plain interface method every implementer must provide a body for.
     */
    @Override
    public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
        throw new UnsupportedOperationException(
                "GitLabProviderAdapter.getBlobContent is not implemented — GitLab is out of scope for "
                        + "the sync-conflict-detail feature today (unverified against a real GitLab instance).");
    }

    /** See {@link #getBlobContent}'s javadoc — same stub, same reason. */
    @Override
    public Optional<GitProviderPort.GitCommitInfo> findCommitForBlob(GitRepoRef repo, String branch, String path, String blobSha) {
        throw new UnsupportedOperationException(
                "GitLabProviderAdapter.findCommitForBlob is not implemented — GitLab is out of scope for "
                        + "the sync-conflict-detail feature today (unverified against a real GitLab instance).");
    }

    /**
     * GitLab's project hooks API: {@code GET /projects/:id/hooks} to find a hook whose {@code url}
     * equals {@code callbackUrl} (then {@code PUT /projects/:id/hooks/:hook_id} to refresh its token),
     * else {@code POST /projects/:id/hooks} with {@code push_events: true} and {@code token} (sent back
     * verbatim as {@code X-Gitlab-Token}). Unit-tested against {@code MockRestServiceServer} only,
     * like the rest of this adapter.
     */
    @Override
    public WebhookRegistration ensurePushWebhook(GitRepoRef repo, String callbackUrl, String secret) {
        String hooksUri = baseUrl + "/api/v4/projects/" + projectPath(repo) + "/hooks";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", callbackUrl);
        body.put("token", secret);
        body.put("push_events", true);
        try {
            List<HookResponse> hooks = restClient.get().uri(URI.create(hooksUri)).retrieve()
                    .body(new ParameterizedTypeReference<List<HookResponse>>() { });
            if (hooks != null) {
                for (HookResponse hook : hooks) {
                    if (callbackUrl.equals(hook.url())) {
                        restClient.put().uri(URI.create(hooksUri + "/" + hook.id())).body(body)
                                .retrieve().toBodilessEntity();
                        return WebhookRegistration.UPDATED;
                    }
                }
            }
            restClient.post().uri(URI.create(hooksUri)).body(body).retrieve().toBodilessEntity();
            return WebhookRegistration.CREATED;
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap("ensure push webhook", repo, e);
        }
    }

    // ---- internals ----

    private FileResponse fetchFileOrNull(GitRepoRef repo, String path, String branch) {
        URI uri = URI.create(fileEndpoint(repo, path) + "?ref=" + encode(branch));
        try {
            return restClient.get().uri(uri).retrieve().body(FileResponse.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return null;
            }
            throw wrap("fetch file " + path + "@" + branch, repo, e);
        } catch (ResourceAccessException e) {
            throw wrap("fetch file " + path + "@" + branch, repo, e);
        }
    }

    private void createFile(GitRepoRef repo, String path, String branch, String content, String commitMessage) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("branch", branch);
        body.put("content", content);
        body.put("commit_message", commitMessage);
        writeFile(true, repo, path, body);
    }

    private void updateFile(GitRepoRef repo, String path, String branch, String content, String commitMessage,
                             String lastCommitId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("branch", branch);
        body.put("content", content);
        body.put("commit_message", commitMessage);
        if (lastCommitId != null) {
            body.put("last_commit_id", lastCommitId);
        }
        writeFile(false, repo, path, body);
    }

    private void writeFile(boolean create, GitRepoRef repo, String path, Map<String, Object> body) {
        URI uri = URI.create(fileEndpoint(repo, path));
        try {
            RestClient.RequestBodySpec spec = create
                    ? restClient.post().uri(uri)
                    : restClient.put().uri(uri);
            spec.body(body).retrieve().toBodilessEntity();
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw wrap((create ? "create" : "update") + " file " + path, repo, e);
        }
    }

    private Optional<String> branchTipCommitSha(GitRepoRef repo, String branch) {
        URI uri = URI.create(baseUrl + "/api/v4/projects/" + projectPath(repo) + "/repository/branches/" + encode(branch));
        try {
            BranchResponse response = restClient.get().uri(uri).retrieve().body(BranchResponse.class);
            return response == null || response.commit() == null ? Optional.empty() : Optional.of(response.commit().id());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw wrap("fetch branch tip for " + branch, repo, e);
        } catch (ResourceAccessException e) {
            throw wrap("fetch branch tip for " + branch, repo, e);
        }
    }

    private String fileEndpoint(GitRepoRef repo, String path) {
        return baseUrl + "/api/v4/projects/" + projectPath(repo) + "/repository/files/" + encode(path);
    }

    private static String projectPath(GitRepoRef repo) {
        return encode(repo.owner() + "/" + repo.name());
    }

    /**
     * Percent-encodes a path segment per GitLab's documented requirement that slashes in a
     * namespaced project path or a file path be percent-encoded ({@code %2F}) — plain
     * {@link URLEncoder} already does that (it encodes every non-unreserved character including
     * {@code /}), but it also encodes a space as {@code +} (form-encoding convention) rather than
     * {@code %20}, which would be wrong inside a URL path — hence the follow-up replace.
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String decodeBase64(String content) {
        if (content == null) {
            return null;
        }
        // getMimeDecoder (not getDecoder) tolerates the line-wrapped base64 GitLab's API returns
        // for larger files.
        return new String(Base64.getMimeDecoder().decode(content), StandardCharsets.UTF_8);
    }

    private static String stripTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private static GitProviderException wrap(String action, GitRepoRef repo, Exception cause) {
        return new GitProviderException("GitLab API call failed: " + action + " on "
                + repo.owner() + "/" + repo.name(), cause);
    }

    // ---- response DTOs (ignoreUnknown: GitLab responses carry many more fields than we need) ----

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FileResponse(
            String content,
            @JsonProperty("blob_id") String blobId,
            @JsonProperty("last_commit_id") String lastCommitId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BranchResponse(CommitRef commit) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CommitRef(String id) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CommitResponse(String id) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MergeRequestResponse(long iid, @JsonProperty("web_url") String webUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record HookResponse(long id, String url) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TreeEntry(String path, String type) {
    }
}
