package com.platform.giteasync;

import com.platform.domain.GitProvider;
import com.platform.sync.git.GitProviderPort.GitCommitInfo;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * {@link GiteaProviderAdapter#compareRefs}, exercised against the REAL response shape Gitea's
 * compare endpoint returns — confirmed live via {@code curl} against a running seeded
 * {@code infra/docker-compose.yml} Gitea instance
 * ({@code GET /repos/platform-bot/test-repo/compare/<base>...<head>}): only
 * {@code {total_commits, commits: [{..., files: [{filename, status}]}]}}, with no top-level
 * {@code ahead_by}/{@code behind_by}/{@code files} fields the way GitHub's Compare API has. This
 * test fixes both real, live-observed commit shapes ("no diff" — {@code total_commits: 0,
 * commits: []} — and "3 commits, each touching one file") and asserts the two-call
 * ahead/behind derivation {@link GiteaProviderAdapter#compareRefs}'s javadoc documents.
 */
class GiteaProviderAdapterTest {

    // Mock server base URL; mirrors the compose Gitea's published host port.
    private static final String BASE_URL = "http://localhost:23001";
    private static final GitRepoRef REPO = new GitRepoRef("platform-bot", "test-repo");

    private MockRestServiceServer server;
    private GiteaProviderAdapter adapter;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        adapter = new GiteaProviderAdapter(BASE_URL, builder.build());
    }

    @Test
    void providerIsGitea() {
        assertThat(adapter.provider()).isEqualTo(GitProvider.GITEA);
    }

    @Test
    void compareRefs_derivesAheadBehindAndChangedFilesFromTwoCompareCalls() {
        // Forward: base..head — 2 commits unique to head, touching two files.
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/compare/main...oracle-fresh"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "total_commits": 2,
                          "commits": [
                            {
                              "sha": "aaa111",
                              "files": [
                                {"filename": "agents/oracle/agent.yaml", "status": "modified"}
                              ]
                            },
                            {
                              "sha": "bbb222",
                              "files": [
                                {"filename": "tools/search/tool.yaml", "status": "added"}
                              ]
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        // Backward: head..base — 1 commit unique to base (main is 1 ahead in the other direction).
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/compare/oracle-fresh...main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "total_commits": 1,
                          "commits": [
                            {
                              "sha": "ccc333",
                              "files": [
                                {"filename": "agents/oracle/agent.yaml", "status": "modified"}
                              ]
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        GitCompareResult result = adapter.compareRefs(REPO, "main", "oracle-fresh");

        assertThat(result.aheadBy()).isEqualTo(2);
        assertThat(result.behindBy()).isEqualTo(1);
        assertThat(result.changedFilePaths())
                .containsExactly("agents/oracle/agent.yaml", "tools/search/tool.yaml");
        server.verify();
    }

    @Test
    void compareRefs_identicalBranches_returnsZeroAheadBehindAndNoFiles() {
        String noDiffResponse = """
                {
                  "total_commits": 0,
                  "commits": []
                }
                """;
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/compare/main...main"))
                .andRespond(withSuccess(noDiffResponse, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/compare/main...main"))
                .andRespond(withSuccess(noDiffResponse, MediaType.APPLICATION_JSON));

        GitCompareResult result = adapter.compareRefs(REPO, "main", "main");

        assertThat(result.aheadBy()).isZero();
        assertThat(result.behindBy()).isZero();
        assertThat(result.changedFilePaths()).isEmpty();
    }

    @Test
    void getBlobContent_decodesBase64ContentFromGitBlobResponse() {
        String encoded = Base64.getEncoder().encodeToString("name: oracle\n".getBytes());
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/git/blobs/blob-sha-1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "content": "%s",
                          "encoding": "base64",
                          "sha": "blob-sha-1",
                          "size": 13
                        }
                        """.formatted(encoded), MediaType.APPLICATION_JSON));

        Optional<String> content = adapter.getBlobContent(REPO, "blob-sha-1");

        assertThat(content).contains("name: oracle\n");
        server.verify();
    }

    @Test
    void getBlobContent_blankSha_returnsEmptyWithoutCallingServer() {
        assertThat(adapter.getBlobContent(REPO, "")).isEmpty();
        assertThat(adapter.getBlobContent(REPO, null)).isEmpty();
    }

    @Test
    void findCommitForBlob_matchesByRefetchingFileContentShaAtEachCandidateCommit() {
        // List of commits touching the path, most-recent-first — this is the real shape
        // GET .../commits?path=...&files=false returns (no per-commit blob sha, per Gitea's
        // CommitAffectedFiles swagger definition).
        server.expect(requestTo(BASE_URL
                        + "/api/v1/repos/platform-bot/test-repo/commits?sha=main&path=agents%2Foracle%2Fagent.yaml"
                        + "&limit=20&stat=false&verification=false&files=false"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {
                            "sha": "commit-2",
                            "created": "2026-01-02T00:00:00Z",
                            "commit": {"message": "second edit", "author": {"name": "Bo"}}
                          },
                          {
                            "sha": "commit-1",
                            "created": "2026-01-01T00:00:00Z",
                            "commit": {"message": "first edit", "author": {"name": "Ada"}}
                          }
                        ]
                        """, MediaType.APPLICATION_JSON));

        String encodedNewer = Base64.getEncoder().encodeToString("v2".getBytes());
        server.expect(requestTo(BASE_URL
                        + "/api/v1/repos/platform-bot/test-repo/contents/agents/oracle/agent.yaml?ref=commit-2"))
                .andRespond(withSuccess("""
                        {"content": "%s", "sha": "blob-sha-newer"}
                        """.formatted(encodedNewer), MediaType.APPLICATION_JSON));

        String encodedOlder = Base64.getEncoder().encodeToString("v1".getBytes());
        server.expect(requestTo(BASE_URL
                        + "/api/v1/repos/platform-bot/test-repo/contents/agents/oracle/agent.yaml?ref=commit-1"))
                .andRespond(withSuccess("""
                        {"content": "%s", "sha": "blob-sha-target"}
                        """.formatted(encodedOlder), MediaType.APPLICATION_JSON));

        Optional<GitCommitInfo> result =
                adapter.findCommitForBlob(REPO, "main", "agents/oracle/agent.yaml", "blob-sha-target");

        assertThat(result).isPresent();
        assertThat(result.get().message()).isEqualTo("first edit");
        assertThat(result.get().authorName()).isEqualTo("Ada");
        assertThat(result.get().committedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        server.verify();
    }

    @Test
    void findCommitForBlob_noCommitMatchesWithinLookback_returnsEmpty() {
        server.expect(requestTo(BASE_URL
                        + "/api/v1/repos/platform-bot/test-repo/commits?sha=main&path=agents%2Foracle%2Fagent.yaml"
                        + "&limit=20&stat=false&verification=false&files=false"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        Optional<GitCommitInfo> result =
                adapter.findCommitForBlob(REPO, "main", "agents/oracle/agent.yaml", "blob-sha-target");

        assertThat(result).isEmpty();
    }

    @Test
    void findCommitForBlob_blankInputs_returnEmptyWithoutCallingServer() {
        assertThat(adapter.findCommitForBlob(REPO, "main", "agents/oracle/agent.yaml", "")).isEmpty();
        assertThat(adapter.findCommitForBlob(REPO, "main", null, "blob-sha")).isEmpty();
        assertThat(adapter.findCommitForBlob(REPO, null, "agents/oracle/agent.yaml", "blob-sha")).isEmpty();
    }

    private static final String HOOK_URL = "http://backend:8080/webhooks/gitea";

    @Test
    void ensurePushWebhook_createsAGiteaJsonPushHookWhenNoneMatches() {
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/hooks"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": 3, "type": "gitea", "config": {"url": "http://elsewhere.example/hook"}}]
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/hooks"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("gitea"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.config.url").value(HOOK_URL))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.config.content_type").value("json"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.config.secret").value("test-secret"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.events[0]").value("push"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.active").value(true))
                .andRespond(withSuccess("{\"id\": 4}", MediaType.APPLICATION_JSON));

        assertThat(adapter.ensurePushWebhook(REPO, HOOK_URL, "test-secret"))
                .isEqualTo(com.platform.sync.git.GitProviderPort.WebhookRegistration.CREATED);
        server.verify();
    }

    @Test
    void ensurePushWebhook_updatesTheExistingHookWithTheSameUrlInsteadOfDuplicating() {
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/hooks"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": 7, "type": "gitea", "config": {"url": "%s", "content_type": "json"}}]
                        """.formatted(HOOK_URL), MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/repos/platform-bot/test-repo/hooks/7"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.config.secret").value("test-secret"))
                .andRespond(withSuccess("{\"id\": 7}", MediaType.APPLICATION_JSON));

        assertThat(adapter.ensurePushWebhook(REPO, HOOK_URL, "test-secret"))
                .isEqualTo(com.platform.sync.git.GitProviderPort.WebhookRegistration.UPDATED);
        server.verify();
    }
}
