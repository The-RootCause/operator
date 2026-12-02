package com.platform.gitlabsync;

import com.platform.domain.GitProvider;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderException;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Asserts the exact HTTP method/path/headers/body {@link GitLabProviderAdapter} sends for each
 * {@code GitProviderPort} operation against GitLab's real REST v4 shapes, using
 * {@link MockRestServiceServer} bound to the adapter's own {@link RestClient.Builder} — no real
 * network call, but the wire format is exercised exactly as production code would send it.
 */
class GitLabProviderAdapterTest {

    private static final String BASE_URL = "https://gitlab.example.com";
    private static final GitRepoRef REPO = new GitRepoRef("acme", "widgets");
    private static final String PROJECT_PATH = "acme%2Fwidgets";

    private MockRestServiceServer server;
    private GitLabProviderAdapter adapter;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        adapter = new GitLabProviderAdapter(BASE_URL, "glpat-secret-token", builder);
    }

    @Test
    void providerIsGitlab() {
        assertThat(adapter.provider()).isEqualTo(GitProvider.GITLAB);
    }

    @Test
    void getFileContent_found_decodesBase64AndReturnsBlobId() {
        String rawContent = "name: my-agent\n";
        String base64Content = Base64.getEncoder().encodeToString(rawContent.getBytes());

        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH
                        + "/repository/files/agents%2Fmy-agent%2Fagent.yaml?ref=main"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("PRIVATE-TOKEN", "glpat-secret-token"))
                .andRespond(withSuccess("""
                        {
                          "file_name": "agent.yaml",
                          "file_path": "agents/my-agent/agent.yaml",
                          "content": "%s",
                          "encoding": "base64",
                          "ref": "main",
                          "blob_id": "blob-sha-123",
                          "commit_id": "commit-sha-abc",
                          "last_commit_id": "commit-sha-abc"
                        }
                        """.formatted(base64Content), MediaType.APPLICATION_JSON));

        Optional<GitFileContent> result = adapter.getFileContent(REPO, "agents/my-agent/agent.yaml", "main");

        assertThat(result).isPresent();
        assertThat(result.get().content()).isEqualTo(rawContent);
        assertThat(result.get().contentSha()).isEqualTo("blob-sha-123");
        server.verify();
    }

    @Test
    void getFileContent_notFound_returnsEmptyWithoutThrowing() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH
                        + "/repository/files/missing.yaml?ref=main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"404 File Not Found\"}"));

        Optional<GitFileContent> result = adapter.getFileContent(REPO, "missing.yaml", "main");

        assertThat(result).isEmpty();
        server.verify();
    }

    @Test
    void writeFileDirect_create_postsWithoutLastCommitId_andFetchesNewShas() {
        String fileUrl = BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/files/tools%2Fnew.yaml";

        server.expect(requestTo(fileUrl))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.branch").value("main"))
                .andExpect(jsonPath("$.content").value("kind: HTTP\n"))
                .andExpect(jsonPath("$.commit_message").value("add tool"))
                .andExpect(jsonPath("$.last_commit_id").doesNotExist())
                .andRespond(withSuccess("{\"file_path\":\"tools/new.yaml\",\"branch\":\"main\"}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/branches/main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"name\":\"main\",\"commit\":{\"id\":\"new-commit-sha\"}}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(fileUrl + "?ref=main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"content\":\"a2luZDogSFRUUAo=\",\"blob_id\":\"new-blob-sha\"}", MediaType.APPLICATION_JSON));

        GitCommitResult result = adapter.writeFileDirect(REPO, "tools/new.yaml", "main", "kind: HTTP\n", null, "add tool");

        assertThat(result.commitSha()).isEqualTo("new-commit-sha");
        assertThat(result.contentSha()).isEqualTo("new-blob-sha");
        server.verify();
    }

    @Test
    void writeFileDirect_update_fetchesLastCommitIdFirst_thenPutsWithIt() {
        String fileUrl = BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/files/tools%2Fexisting.yaml";

        // Fresh GET before the PUT, to obtain last_commit_id.
        server.expect(requestTo(fileUrl + "?ref=main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"content\":\"b2xk\",\"blob_id\":\"old-blob-sha\",\"last_commit_id\":\"prior-commit-sha\"}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo(fileUrl))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.branch").value("main"))
                .andExpect(jsonPath("$.content").value("kind: HTTP\nupdated: true\n"))
                .andExpect(jsonPath("$.commit_message").value("update tool"))
                .andExpect(jsonPath("$.last_commit_id").value("prior-commit-sha"))
                .andRespond(withSuccess("{\"file_path\":\"tools/existing.yaml\",\"branch\":\"main\"}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/branches/main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"name\":\"main\",\"commit\":{\"id\":\"new-commit-sha-2\"}}", MediaType.APPLICATION_JSON));

        server.expect(requestTo(fileUrl + "?ref=main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"content\":\"bmV3\",\"blob_id\":\"new-blob-sha-2\"}", MediaType.APPLICATION_JSON));

        GitCommitResult result = adapter.writeFileDirect(
                REPO, "tools/existing.yaml", "main", "kind: HTTP\nupdated: true\n", "old-blob-sha", "update tool");

        assertThat(result.commitSha()).isEqualTo("new-commit-sha-2");
        assertThat(result.contentSha()).isEqualTo("new-blob-sha-2");
        server.verify();
    }

    @Test
    void createBranch_postsBranchAndRef_returnsTipCommitSha() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/branches"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.branch").value("sync/abc12345"))
                .andExpect(jsonPath("$.ref").value("main"))
                .andRespond(withSuccess(
                        "{\"name\":\"sync/abc12345\",\"commit\":{\"id\":\"tip-sha\"}}", MediaType.APPLICATION_JSON));

        String tipSha = adapter.createBranch(REPO, "sync/abc12345", "main");

        assertThat(tipSha).isEqualTo("tip-sha");
        server.verify();
    }

    @Test
    void commitFileToBranch_sendsSingleActionCommit_returnsCommitSha_nullContentSha() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/commits"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.branch").value("sync/abc12345"))
                .andExpect(jsonPath("$.commit_message").value("update file"))
                .andExpect(jsonPath("$.actions[0].action").value("update"))
                .andExpect(jsonPath("$.actions[0].file_path").value("agents/x/agent.yaml"))
                .andExpect(jsonPath("$.actions[0].content").value("kind: x\n"))
                .andRespond(withSuccess("{\"id\":\"commit-sha-xyz\"}", MediaType.APPLICATION_JSON));

        GitCommitResult result = adapter.commitFileToBranch(
                REPO, "sync/abc12345", "agents/x/agent.yaml", "kind: x\n", "old-sha", "update file");

        assertThat(result.commitSha()).isEqualTo("commit-sha-xyz");
        assertThat(result.contentSha()).isNull();
        server.verify();
    }

    @Test
    void commitFileToBranch_newFile_usesCreateAction() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/commits"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.actions[0].action").value("create"))
                .andRespond(withSuccess("{\"id\":\"commit-sha-new\"}", MediaType.APPLICATION_JSON));

        adapter.commitFileToBranch(REPO, "sync/abc12345", "agents/new/agent.yaml", "kind: y\n", null, "add file");

        server.verify();
    }

    @Test
    void openChangeRequest_postsSourceAndTarget_usesIidNotId() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/merge_requests"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.source_branch").value("sync/abc12345"))
                .andExpect(jsonPath("$.target_branch").value("main"))
                .andExpect(jsonPath("$.title").value("platform-sync: update agents/x/agent.yaml"))
                .andExpect(jsonPath("$.description").value("commit body"))
                .andRespond(withSuccess(
                        "{\"id\":98765,\"iid\":42,\"web_url\":\"https://gitlab.example.com/acme/widgets/-/merge_requests/42\"}",
                        MediaType.APPLICATION_JSON));

        GitChangeRequestRef ref = adapter.openChangeRequest(
                REPO, "sync/abc12345", "main", "platform-sync: update agents/x/agent.yaml", "commit body");

        assertThat(ref.id()).isEqualTo("42");
        assertThat(ref.url()).isEqualTo("https://gitlab.example.com/acme/widgets/-/merge_requests/42");
        assertThat(ref.sourceBranch()).isEqualTo("sync/abc12345");
        server.verify();
    }

    @Test
    void deleteFile_sendsDeleteWithBranchAndMessage_thenFetchesTipShaForCommitSha() {
        String fileUrl = BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/files/tools%2Fold.yaml";

        server.expect(requestTo(fileUrl))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(jsonPath("$.branch").value("main"))
                .andExpect(jsonPath("$.commit_message").value("delete tool"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/branches/main"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"name\":\"main\",\"commit\":{\"id\":\"delete-commit-sha\"}}", MediaType.APPLICATION_JSON));

        GitCommitResult result = adapter.deleteFile(REPO, "tools/old.yaml", "main", "old-blob-sha", "delete tool");

        assertThat(result.commitSha()).isEqualTo("delete-commit-sha");
        assertThat(result.contentSha()).isNull();
        server.verify();
    }

    @Test
    void serverError_wrappedAsGitProviderException() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/repository/branches"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"boom\"}"));

        assertThatThrownBy(() -> adapter.createBranch(REPO, "sync/x", "main"))
                .isInstanceOf(GitProviderException.class);
        server.verify();
    }

    private static final String HOOK_URL = "https://platform.example.com/webhooks/gitlab";

    @Test
    void ensurePushWebhook_createsAPushHookWithTokenWhenNoneMatches() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/hooks"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\": 1, \"url\": \"https://elsewhere.example/hook\"}]",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/hooks"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.url").value(HOOK_URL))
                .andExpect(jsonPath("$.token").value("test-secret"))
                .andExpect(jsonPath("$.push_events").value(true))
                .andRespond(withSuccess("{\"id\": 2}", MediaType.APPLICATION_JSON));

        assertThat(adapter.ensurePushWebhook(REPO, HOOK_URL, "test-secret"))
                .isEqualTo(com.platform.sync.git.GitProviderPort.WebhookRegistration.CREATED);
        server.verify();
    }

    @Test
    void ensurePushWebhook_updatesTheExistingHookWithTheSameUrl() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/hooks"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\": 9, \"url\": \"" + HOOK_URL + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v4/projects/" + PROJECT_PATH + "/hooks/9"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.token").value("test-secret"))
                .andRespond(withSuccess("{\"id\": 9}", MediaType.APPLICATION_JSON));

        assertThat(adapter.ensurePushWebhook(REPO, HOOK_URL, "test-secret"))
                .isEqualTo(com.platform.sync.git.GitProviderPort.WebhookRegistration.UPDATED);
        server.verify();
    }
}
