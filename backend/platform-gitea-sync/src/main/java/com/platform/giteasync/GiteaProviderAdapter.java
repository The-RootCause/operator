package com.platform.giteasync;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.GitProvider;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.GitCommitInfo;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitRepoRef;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link GitProviderPort} implementation backed by Gitea's REST API v1
 * (https://docs.gitea.com/api/1.22/), which is intentionally GitHub-Contents-API-shaped, called
 * via a plain {@link RestClient} — no Gitea SDK library exists/is used. Every field name below
 * was verified against Gitea's real published Swagger spec ({@code https://gitea.com/swagger.v1.json}),
 * not guessed.
 *
 * <p><b>Auth</b>: HTTP Basic (a fixed local-dev bot username/password — see this module's
 * {@code CLAUDE.md}), not a token. Deliberate: Gitea's token-issuing API mints a random token
 * value the seed script can't pin to a known constant, which would make the docker-compose seeding
 * in {@code infra/gitea/seed.sh} non-deterministic. Gitea's API fully supports Basic Auth on every
 * endpoint used here.
 *
 * <p><b>{@link #commitFileToBranch} needs no separate tree/blob/commit dance</b> (unlike
 * {@code GitHubProviderAdapter}, which uses GitHub's Git Data API for that step): Gitea's Contents
 * API (like GitHub's Contents API, which {@link #writeFileDirect} already uses) is already
 * atomic-branch-aware — the {@code branch} field in the create/update-file request body is simply
 * whichever branch the caller wants the commit to land on, direct or scratch. So both methods
 * share the exact same {@link #putOrPostFile} call, differing only in which branch name is passed.
 */
public class GiteaProviderAdapter implements GitProviderPort {

    private final String baseUrl;
    private final RestClient restClient;

    /**
     * Builds its own internal {@link RestClient} with a {@code Authorization: Basic ...} default
     * header baked in from {@code username}/{@code password}. This is the constructor production
     * wiring uses.
     */
    public GiteaProviderAdapter(String baseUrl, String username, String password) {
        this(baseUrl, RestClient.builder()
                .defaultHeader(HttpHeaders.AUTHORIZATION, basicAuthHeader(username, password))
                .build());
    }

    /**
     * Package-visible constructor accepting a pre-built {@link RestClient} (already carrying its
     * own auth header) — used by this module's live-Gitea integration test so it can attach
     * request/response logging without duplicating the Basic-Auth-header construction.
     */
    GiteaProviderAdapter(String baseUrl, RestClient restClient) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.restClient = restClient;
    }

    private static String basicAuthHeader(String username, String password) {
        String raw = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public GitProvider provider() {
        return GitProvider.GITEA;
    }

    @Override
    public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/contents/" + encodePath(path)
                + (branch != null ? "?ref=" + encodeQueryValue(branch) : "");
        try {
            JsonNode body = get(uri);
            String base64Content = body.path("content").asText();
            String decoded = new String(
                    Base64.getDecoder().decode(base64Content.replaceAll("\\s", "")),
                    StandardCharsets.UTF_8);
            return Optional.of(new GitFileContent(decoded, body.path("sha").asText()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw wrap("getFileContent " + path + "@" + branch, repo, e);
        } catch (RestClientException e) {
            throw wrap("getFileContent " + path + "@" + branch, repo, e);
        }
    }

    /**
     * Gitea's git-data Trees API ({@code GET .../git/trees/{sha}?recursive=true}), which — like
     * GitHub's equivalent — accepts a branch/ref name anywhere it documents a commit sha. Each
     * {@code tree[]} entry's {@code type} is {@code "blob"} (a file) or {@code "tree"} (a
     * directory); only blobs are real file paths, so directory entries are filtered out.
     */
    @Override
    public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/git/trees/" + encodeQueryValue(branch) + "?recursive=true";
        try {
            JsonNode response = get(uri);
            List<String> paths = new ArrayList<>();
            for (JsonNode entry : response.path("tree")) {
                if ("blob".equals(entry.path("type").asText())) {
                    paths.add(entry.path("path").asText());
                }
            }
            return paths;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return List.of();
            }
            throw wrap("listTrackedFiles@" + branch, repo, e);
        } catch (RestClientException e) {
            throw wrap("listTrackedFiles@" + branch, repo, e);
        }
    }

    /** Same {@code Branch}/{@code PayloadCommit} response shape (commit-sha field {@code commit.id}) documented on {@link #createBranch}. */
    @Override
    public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/branches/" + encodeSegment(branch);
        try {
            JsonNode response = get(uri);
            return Optional.of(response.path("commit").path("id").asText());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw wrap("branchHeadCommitSha@" + branch, repo, e);
        } catch (RestClientException e) {
            throw wrap("branchHeadCommitSha@" + branch, repo, e);
        }
    }

    @Override
    public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                            String baseContentSha, String commitMessage) {
        return putOrPostFile(repo, path, branch, content, baseContentSha, commitMessage);
    }

    @Override
    public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("new_branch_name", newBranch);
        body.put("old_ref_name", fromBranch);
        try {
            JsonNode response = post(
                    "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name()) + "/branches",
                    body);
            // Branch.commit is Gitea's PayloadCommit shape, whose commit-sha field is "id" (not
            // "sha" — that field name only applies to the Contents-API's FileCommitResponse).
            return response.path("commit").path("id").asText();
        } catch (RestClientException e) {
            throw wrap("createBranch " + newBranch + " from " + fromBranch, repo, e);
        }
    }

    @Override
    public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                               String baseContentSha, String commitMessage) {
        // See class javadoc: Gitea's Contents API commits directly to whatever branch is named in
        // the request body, so the scratch-branch step is the exact same call as writeFileDirect,
        // just pointed at the scratch branch instead of the environment's real branch.
        return putOrPostFile(repo, path, branch, content, baseContentSha, commitMessage);
    }

    @Override
    public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                  String title, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("head", sourceBranch);
        body.put("base", targetBranch);
        body.put("title", title);
        body.put("body", description);
        try {
            JsonNode response = post(
                    "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name()) + "/pulls",
                    body);
            String number = response.path("number").asText();
            String url = response.path("html_url").asText();
            return new GitChangeRequestRef(number, url, sourceBranch);
        } catch (RestClientException e) {
            throw wrap("openChangeRequest " + sourceBranch + " -> " + targetBranch, repo, e);
        }
    }

    /**
     * Gitea's compare endpoint ({@code GET /repos/{owner}/{repo}/compare/{base}...{head}}, same URL
     * shape as GitHub's — confirmed live against a running seeded instance) returns only
     * {@code {total_commits, commits: [{..., files: [{filename, status}], ...}]}} — there is no
     * direct {@code ahead_by}/{@code behind_by} field the way GitHub's Compare API has. Derived via
     * two calls, exactly as documented on {@link GitProviderPort#compareRefs}: {@code compare(base,
     * head)}'s {@code total_commits} is {@code aheadBy} (commits unique to {@code head}), and its
     * per-commit {@code files[].filename} entries (unioned, order-preserving) are
     * {@code changedFilePaths}; {@code compare(head, base)}'s {@code total_commits} is
     * {@code behindBy} (commits unique to {@code base}) — its files are discarded, matching
     * GitHub's Compare API semantics where the changed-files list is one-directional (base..head),
     * not the union of both directions.
     */
    @Override
    public GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
        CommitRange forward = fetchCompare(repo, base, head);
        CommitRange backward = fetchCompare(repo, head, base);
        return new GitCompareResult(forward.totalCommits(), backward.totalCommits(), forward.changedFilePaths());
    }

    private record CommitRange(int totalCommits, List<String> changedFilePaths) {
    }

    private CommitRange fetchCompare(GitRepoRef repo, String base, String head) {
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/compare/" + encodeQueryValue(base) + "..." + encodeQueryValue(head);
        try {
            JsonNode response = get(uri);
            int totalCommits = response.path("total_commits").asInt();
            Set<String> changedFilePaths = new LinkedHashSet<>();
            for (JsonNode commit : response.path("commits")) {
                for (JsonNode file : commit.path("files")) {
                    changedFilePaths.add(file.path("filename").asText());
                }
            }
            return new CommitRange(totalCommits, List.copyOf(changedFilePaths));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return new CommitRange(0, List.of());
            }
            throw wrap("compareRefs " + base + "..." + head, repo, e);
        } catch (RestClientException e) {
            throw wrap("compareRefs " + base + "..." + head, repo, e);
        }
    }

    @Override
    public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
        // Gitea's Contents API delete (DeleteFileOptions per its swagger def) takes the same
        // sha/branch/message shape as create/update, just DELETE instead of POST/PUT, and a
        // FileDeleteResponse back whose commit-sha field is "commit.sha" — same shape as
        // putOrPostFile's FileCommitResponse, but with content:null since the file no longer exists.
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sha", contentSha);
        body.put("branch", branch);
        body.put("message", commitMessage);
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/contents/" + encodePath(path);
        try {
            JsonNode response = delete(uri, body);
            String newCommitSha = response.path("commit").path("sha").asText();
            return new GitCommitResult(newCommitSha, null);
        } catch (RestClientException e) {
            throw wrap("deleteFile " + path + "@" + branch, repo, e);
        }
    }

    /**
     * Gitea's Git Data API ({@code GET .../git/blobs/{sha}}, verified against Gitea's real
     * published Swagger spec's {@code GitBlobResponse} definition) — {@code content} is base64
     * (per the response's own {@code encoding} field, always {@code "base64"} in practice; decoded
     * defensively only when that field says so).
     */
    @Override
    public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
        if (blobSha == null || blobSha.isBlank()) {
            return Optional.empty();
        }
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/git/blobs/" + encodeSegment(blobSha);
        try {
            JsonNode body = get(uri);
            String content = body.path("content").asText();
            String encoding = body.path("encoding").asText();
            String decoded = "base64".equals(encoding)
                    ? new String(Base64.getDecoder().decode(content.replaceAll("\\s", "")), StandardCharsets.UTF_8)
                    : content;
            return Optional.of(decoded);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw wrap("getBlobContent " + blobSha, repo, e);
        } catch (RestClientException e) {
            throw wrap("getBlobContent " + blobSha, repo, e);
        }
    }

    /** How many of a file's most recent commits (on the given branch) to search when resolving a blob sha back to the commit that produced it — see {@link #findCommitForBlob}. */
    private static final int BLOB_HISTORY_LOOKBACK = 20;

    /**
     * Best-effort resolution of "which commit produced this exact blob at this path", mirroring
     * {@code GitHubDataApiClient#findCommitForBlobOrNull}'s documented lookback-search approach, but
     * via a different mechanism: Gitea's {@code GET .../commits?path=...} list (verified against
     * Gitea's real Swagger spec) returns each matching commit's {@code CommitAffectedFiles} entries
     * as {@code {filename, status}} only — unlike GitHub's per-commit file list, there is no blob
     * sha to compare directly. So for each of the most recent {@link #BLOB_HISTORY_LOOKBACK} commits
     * that touched {@code path} (most-recent-first, the order Gitea already returns), this re-fetches
     * {@code path}'s content-sha at that exact commit via {@link #getFileContent} (passing the
     * commit sha itself as the {@code ref}) and compares it against {@code blobSha} — one list call
     * plus up to {@link #BLOB_HISTORY_LOOKBACK} per-commit content calls. Returns {@link
     * Optional#empty()} — never throws — once the match falls outside the lookback window, same
     * "not a bug" convention as the GitHub implementation.
     */
    @Override
    public Optional<GitCommitInfo> findCommitForBlob(GitRepoRef repo, String branch, String path, String blobSha) {
        if (blobSha == null || blobSha.isBlank() || path == null || branch == null) {
            return Optional.empty();
        }
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/commits?sha=" + encodeQueryValue(branch) + "&path=" + encodeQueryValue(path)
                + "&limit=" + BLOB_HISTORY_LOOKBACK + "&stat=false&verification=false&files=false";
        try {
            JsonNode commits = get(uri);
            for (JsonNode commit : commits) {
                String commitSha = commit.path("sha").asText();
                Optional<GitFileContent> fileAtCommit = getFileContent(repo, path, commitSha);
                if (fileAtCommit.isPresent() && blobSha.equals(fileAtCommit.get().contentSha())) {
                    JsonNode repoCommit = commit.path("commit");
                    String message = repoCommit.path("message").asText(null);
                    String authorName = repoCommit.path("author").path("name").asText(null);
                    Instant committedAt = parseInstantOrNull(commit.path("created").asText(null));
                    return Optional.of(new GitCommitInfo(message, authorName, committedAt));
                }
            }
            return Optional.empty();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw wrap("findCommitForBlob " + path + "@" + branch, repo, e);
        } catch (RestClientException e) {
            throw wrap("findCommitForBlob " + path + "@" + branch, repo, e);
        }
    }

    private static Instant parseInstantOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * Shared implementation for {@link #writeFileDirect} and {@link #commitFileToBranch}: Gitea's
     * Contents API is {@code PUT} to update an existing file (sha supplied — the provider's own
     * compare-and-swap precondition) or {@code POST} to create a brand-new one (sha omitted
     * entirely; per Gitea's own docs, passing {@code sha} for a file that doesn't exist yet errors).
     */
    private GitCommitResult putOrPostFile(GitRepoRef repo, String path, String branch, String content,
                                           String baseContentSha, String commitMessage) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        body.put("message", commitMessage);
        body.put("branch", branch);
        if (baseContentSha != null) {
            body.put("sha", baseContentSha);
        }
        String uri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name())
                + "/contents/" + encodePath(path);
        try {
            JsonNode response = baseContentSha != null ? put(uri, body) : post(uri, body);
            String newContentSha = response.path("content").path("sha").asText();
            String newCommitSha = response.path("commit").path("sha").asText();
            return new GitCommitResult(newCommitSha, newContentSha);
        } catch (RestClientException e) {
            throw wrap((baseContentSha != null ? "updateFile " : "createFile ") + path + "@" + branch, repo, e);
        }
    }

    /**
     * Gitea's repo hooks API: {@code GET /repos/{owner}/{repo}/hooks} to find an existing hook whose
     * {@code config.url} equals {@code callbackUrl} (then {@code PATCH .../hooks/{id}} to refresh its
     * secret/events), else {@code POST .../hooks} with {@code type: gitea}, {@code content_type: json},
     * {@code events: [push]} and the secret Gitea signs every delivery with ({@code X-Gitea-Signature}).
     * Gitea never returns a hook's secret, so an existing hook is always updated rather than compared.
     */
    @Override
    public WebhookRegistration ensurePushWebhook(GitRepoRef repo, String callbackUrl, String secret) {
        String hooksUri = "/repos/" + encodeSegment(repo.owner()) + "/" + encodeSegment(repo.name()) + "/hooks";
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("url", callbackUrl);
        config.put("content_type", "json");
        config.put("secret", secret);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("config", config);
        body.put("events", List.of("push"));
        body.put("active", true);
        try {
            JsonNode existing = get(hooksUri);
            if (existing != null) {
                for (JsonNode hook : existing) {
                    if (callbackUrl.equals(hook.path("config").path("url").asText(null))) {
                        patch(hooksUri + "/" + hook.path("id").asLong(), body);
                        return WebhookRegistration.UPDATED;
                    }
                }
            }
            Map<String, Object> create = new LinkedHashMap<>();
            create.put("type", "gitea");
            create.putAll(body);
            post(hooksUri, create);
            return WebhookRegistration.CREATED;
        } catch (RestClientException e) {
            throw wrap("ensurePushWebhook", repo, e);
        }
    }

    private JsonNode patch(String path, Object body) {
        return restClient.patch().uri(URI.create(baseUrl + "/api/v1" + path)).body(body).retrieve().body(JsonNode.class);
    }

    private JsonNode get(String path) {
        return restClient.get().uri(URI.create(baseUrl + "/api/v1" + path)).retrieve().body(JsonNode.class);
    }

    private JsonNode post(String path, Object body) {
        return restClient.post().uri(URI.create(baseUrl + "/api/v1" + path)).body(body).retrieve().body(JsonNode.class);
    }

    private JsonNode put(String path, Object body) {
        return restClient.put().uri(URI.create(baseUrl + "/api/v1" + path)).body(body).retrieve().body(JsonNode.class);
    }

    private JsonNode delete(String path, Object body) {
        return restClient.method(HttpMethod.DELETE).uri(URI.create(baseUrl + "/api/v1" + path))
                .body(body).retrieve().body(JsonNode.class);
    }

    private static GitProviderException wrap(String operation, GitRepoRef repo, Exception cause) {
        return new GitProviderException(
                "Gitea API call failed: " + operation + " on " + repo.owner() + "/" + repo.name(), cause);
    }

    /** Encodes a single path segment (owner, repo name) for use in a URI path. */
    private static String encodeSegment(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * Encodes a file path for use in a URI path, preserving {@code /} as the directory separator
     * (encoding it as a single segment via {@link #encodeSegment} would turn it into {@code %2F},
     * which some servers — Gitea included — don't decode back before routing, breaking any
     * directory structure in the path).
     */
    private static String encodePath(String path) {
        String[] segments = path.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(encodeSegment(segments[i]));
        }
        return sb.toString();
    }

    private static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
