package com.platform.sync.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.GitProvider;
import com.platform.sync.ChangeOrigin;
import com.platform.sync.EnvironmentSyncListener;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderPort.GitCompareResult;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link GitProviderWebhookController} end to end through the real {@link BranchSyncCoordinator}:
 * a correctly signed Gitea / correctly tokened GitLab push dispatches a sync of exactly the
 * environment tracking that provider + repo + branch; a missing/invalid secret is a 401 that
 * dispatches nothing; a verified non-push event is acknowledged and ignored.
 */
class GitProviderWebhookControllerTest {

    private static final String PROJECT_SECRET = "test-secret";
    private static final UUID GITEA_ENV = UUID.randomUUID();
    private static final UUID GITLAB_ENV = UUID.randomUUID();
    private static final String BEFORE = "1111111111111111111111111111111111111111";
    private static final String AFTER = "2222222222222222222222222222222222222222";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private EnvironmentSyncListener syncListener;
    private GitProviderPort giteaPort;
    private GitProviderPort gitLabPort;
    private GitProviderWebhookController controller;
    private final Set<String> seenDeliveries = new HashSet<>();

    @BeforeEach
    void setUp() {
        syncListener = mock(EnvironmentSyncListener.class);
        giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        gitLabPort = mock(GitProviderPort.class);
        when(gitLabPort.provider()).thenReturn(GitProvider.GITLAB);
        when(gitLabPort.compareRefs(any(), any(), any())).thenThrow(new UnsupportedOperationException("no compare"));

        EnvironmentLookup lookup = (provider, owner, name, branch) -> {
            if (provider == GitProvider.GITEA && owner.equals("platform-bot") && name.equals("test-repo")
                    && branch.equals("main")) {
                return List.of(GITEA_ENV);
            }
            if (provider == GitProvider.GITLAB && owner.equals("example-group/sub") && name.equals("agents")
                    && branch.equals("staging")) {
                return List.of(GITLAB_ENV);
            }
            return List.of();
        };
        GitWebhookSecretResolver resolver = (provider, owner, name) ->
                "platform-bot".equals(owner) || "example-group/sub".equals(owner) ? List.of(PROJECT_SECRET) : List.of();
        BranchSyncCoordinator coordinator = new BranchSyncCoordinator(
                lookup, syncListener, new GitProviderRegistry(List.of(giteaPort, gitLabPort)));
        controller = new GitProviderWebhookController(objectMapper, resolver,
                deliveryId -> !seenDeliveries.add(deliveryId), coordinator);
    }

    // ---- Gitea ----

    private static byte[] giteaPush(String branch, String commitsJson, int totalCommits) {
        return ("""
                {"ref":"refs/heads/%s","before":"%s","after":"%s","total_commits":%d,
                 "commits":%s,
                 "head_commit":{"id":"%s","message":"Edit agent"},
                 "repository":{"name":"test-repo","full_name":"platform-bot/test-repo",
                               "owner":{"login":"platform-bot","username":"platform-bot"}}}
                """).formatted(branch, BEFORE, AFTER, totalCommits, commitsJson, AFTER)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static final String GITEA_COMMITS = """
            [{"id":"%s","message":"Edit agent","added":["tools/search/tool.yaml"],
              "modified":["agents/oracle/agent.yaml","README.md"],"removed":[]}]
            """.formatted(AFTER);

    @Test
    void validGiteaPushDispatchesSyncForTheTrackingEnvironment() {
        byte[] body = giteaPush("main", GITEA_COMMITS, 1);

        ResponseEntity<Void> response = controller.receiveGitea(
                GitWebhookSecretVerifier.giteaSignature(body, PROJECT_SECRET), "push", "delivery-1", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ArgumentCaptor<ChangeOrigin> origin = ArgumentCaptor.forClass(ChangeOrigin.class);
        verify(syncListener).onBranchUpdated(eq(GITEA_ENV), eq(AFTER), origin.capture());
        assertThat(origin.getValue().changedFilePaths())
                .containsExactly("tools/search/tool.yaml", "agents/oracle/agent.yaml");
        assertThat(origin.getValue().previousSha()).isEqualTo(BEFORE);
        assertThat(origin.getValue().isExternal()).isTrue();
        // The payload listed every file, so no compare API call was needed.
        verify(giteaPort, never()).compareRefs(any(), any(), any());
    }

    @Test
    void giteaPushWithTruncatedCommitListUsesTheCompareApi() {
        when(giteaPort.compareRefs(new GitRepoRef("platform-bot", "test-repo"), BEFORE, AFTER))
                .thenReturn(new GitCompareResult(30, 0, List.of("agents/oracle/agent.yaml")));
        byte[] body = giteaPush("main", GITEA_COMMITS, 30);

        controller.receiveGitea(GitWebhookSecretVerifier.giteaSignature(body, PROJECT_SECRET), "push", null, body);

        ArgumentCaptor<ChangeOrigin> origin = ArgumentCaptor.forClass(ChangeOrigin.class);
        verify(syncListener).onBranchUpdated(eq(GITEA_ENV), eq(AFTER), origin.capture());
        assertThat(origin.getValue().changedFilePaths()).containsExactly("agents/oracle/agent.yaml");
    }

    @Test
    void giteaPushToAnUntrackedBranchDispatchesNothing() {
        byte[] body = giteaPush("feature-unknown", GITEA_COMMITS, 1);

        ResponseEntity<Void> response = controller.receiveGitea(
                GitWebhookSecretVerifier.giteaSignature(body, PROJECT_SECRET), "push", null, body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(syncListener);
    }

    @Test
    void giteaInvalidOrMissingSignatureIs401AndDispatchesNothing() {
        byte[] body = giteaPush("main", GITEA_COMMITS, 1);

        assertThat(controller.receiveGitea(GitWebhookSecretVerifier.giteaSignature(body, "wrong-test-secret"),
                "push", null, body).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.receiveGitea(null, "push", null, body).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(syncListener);
    }

    @Test
    void giteaVerifiedNonPushEventIsIgnoredWith200() {
        byte[] body = giteaPush("main", GITEA_COMMITS, 1);

        ResponseEntity<Void> response = controller.receiveGitea(
                GitWebhookSecretVerifier.giteaSignature(body, PROJECT_SECRET), "create", null, body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(syncListener);
    }

    @Test
    void giteaDuplicateDeliveryIsProcessedOnce() {
        byte[] body = giteaPush("main", GITEA_COMMITS, 1);
        String signature = GitWebhookSecretVerifier.giteaSignature(body, PROJECT_SECRET);

        controller.receiveGitea(signature, "push", "delivery-dup", body);
        controller.receiveGitea(signature, "push", "delivery-dup", body);

        verify(syncListener).onBranchUpdated(eq(GITEA_ENV), eq(AFTER), any());
    }

    // ---- GitLab ----

    private static byte[] gitLabPush(String commitsJson, int totalCommits) {
        return ("""
                {"object_kind":"push","ref":"refs/heads/staging","before":"%s","after":"%s",
                 "total_commits_count":%d,
                 "project":{"path_with_namespace":"example-group/sub/agents"},
                 "commits":%s}
                """).formatted(BEFORE, AFTER, totalCommits, commitsJson).getBytes(StandardCharsets.UTF_8);
    }

    private static final String GITLAB_COMMITS = """
            [{"id":"%s","message":"Edit tool","added":[],"modified":["tools/search/tool.yaml"],
              "removed":["agents/old/agent.yaml"]}]
            """.formatted(AFTER);

    @Test
    void validGitLabPushDispatchesSyncForTheTrackingEnvironment() {
        byte[] body = gitLabPush(GITLAB_COMMITS, 1);

        ResponseEntity<Void> response = controller.receiveGitLab(PROJECT_SECRET, "Push Hook", "uuid-1", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ArgumentCaptor<ChangeOrigin> origin = ArgumentCaptor.forClass(ChangeOrigin.class);
        verify(syncListener).onBranchUpdated(eq(GITLAB_ENV), eq(AFTER), origin.capture());
        assertThat(origin.getValue().changedFilePaths())
                .containsExactly("tools/search/tool.yaml", "agents/old/agent.yaml");
    }

    @Test
    void gitLabTruncatedPushFallsBackToAFullResync() {
        byte[] body = gitLabPush(GITLAB_COMMITS, 25);

        controller.receiveGitLab(PROJECT_SECRET, "Push Hook", null, body);

        verify(syncListener).onBranchFullResyncRequested(GITLAB_ENV, AFTER);
        verify(syncListener, never()).onBranchUpdated(any(), any(), any());
    }

    @Test
    void gitLabInvalidOrMissingTokenIs401AndDispatchesNothing() {
        byte[] body = gitLabPush(GITLAB_COMMITS, 1);

        assertThat(controller.receiveGitLab("wrong-test-secret", "Push Hook", null, body).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.receiveGitLab(null, "Push Hook", null, body).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(syncListener);
    }

    @Test
    void gitLabVerifiedNonPushEventIsIgnoredWith200() {
        byte[] body = gitLabPush(GITLAB_COMMITS, 1);

        ResponseEntity<Void> response = controller.receiveGitLab(PROJECT_SECRET, "Tag Push Hook", null, body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(syncListener);
    }
}
