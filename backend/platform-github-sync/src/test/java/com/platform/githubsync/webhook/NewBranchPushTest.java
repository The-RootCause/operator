package com.platform.githubsync.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.GitProvider;
import com.platform.sync.EnvironmentSyncListener;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.webhook.BranchSyncCoordinator;
import com.platform.sync.webhook.EnvironmentLookup;
import com.platform.sync.webhook.ProviderPushPayloads;
import com.platform.sync.webhook.PushEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The first push of a brand-new branch (all-zero {@code before}, or GitHub's {@code created: true})
 * runs a full resync of the environment that maps to provider + repo + branch — there is no previous
 * head to diff against — and is ignored when no environment maps to it. Same for all three providers.
 */
class NewBranchPushTest {

    private static final UUID ENV = UUID.randomUUID();
    private static final String ZERO = PushEvent.ZERO_SHA;
    private static final String BEFORE = "1111111111111111111111111111111111111111";
    private static final String AFTER = "2222222222222222222222222222222222222222";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private EnvironmentSyncListener syncListener;
    private GitProviderPort githubPort;
    private BranchSyncCoordinator coordinator;

    @BeforeEach
    void setUp() {
        syncListener = mock(EnvironmentSyncListener.class);
        githubPort = mock(GitProviderPort.class);
        when(githubPort.provider()).thenReturn(GitProvider.GITHUB);
        GitProviderPort giteaPort = mock(GitProviderPort.class);
        when(giteaPort.provider()).thenReturn(GitProvider.GITEA);
        GitProviderPort gitLabPort = mock(GitProviderPort.class);
        when(gitLabPort.provider()).thenReturn(GitProvider.GITLAB);
        EnvironmentLookup lookup = (provider, owner, name, branch) ->
                "feature-x".equals(branch) ? List.of(ENV) : List.of();
        coordinator = new BranchSyncCoordinator(lookup, syncListener,
                new GitProviderRegistry(List.of(githubPort, giteaPort, gitLabPort)));
    }

    private static String repoPayload(String branch, String before, boolean created) {
        return """
                {"ref":"refs/heads/%s","before":"%s","after":"%s","created":%s,
                 "commits":[{"id":"%s","message":"Add agent","added":["agents/a/agent.yaml"],
                             "modified":[],"removed":[]}],
                 "total_commits":1,"total_commits_count":1,
                 "head_commit":{"id":"%s","message":"Add agent"},
                 "repository":{"name":"agents","owner":{"login":"example-org"}},
                 "project":{"path_with_namespace":"example-org/agents"}}
                """.formatted(branch, before, AFTER, created, AFTER, AFTER);
    }

    @Test
    void githubCreatedBranchPushRunsAFullResync() {
        new PushEventHandler(objectMapper, coordinator).handle(repoPayload("feature-x", ZERO, true));

        verify(syncListener).onBranchFullResyncRequested(ENV, AFTER);
        verify(syncListener, never()).onBranchUpdated(any(), any(), any());
        verify(githubPort, never()).compareRefs(any(), any(), any());
    }

    @Test
    void githubCreatedFlagAloneCountsAsANewBranch() {
        new PushEventHandler(objectMapper, coordinator).handle(repoPayload("feature-x", BEFORE, true));

        verify(syncListener).onBranchFullResyncRequested(ENV, AFTER);
        verify(syncListener, never()).onBranchUpdated(any(), any(), any());
    }

    @Test
    void giteaNewBranchPushRunsAFullResync() throws Exception {
        PushEvent event = ProviderPushPayloads.giteaPush(
                objectMapper.readTree(repoPayload("feature-x", ZERO, false))).orElseThrow();

        coordinator.handlePush(event);

        verify(syncListener).onBranchFullResyncRequested(ENV, AFTER);
        verify(syncListener, never()).onBranchUpdated(any(), any(), any());
    }

    @Test
    void gitLabNewBranchPushRunsAFullResync() throws Exception {
        PushEvent event = ProviderPushPayloads.gitLabPush(
                objectMapper.readTree(repoPayload("feature-x", ZERO, false))).orElseThrow();

        coordinator.handlePush(event);

        verify(syncListener).onBranchFullResyncRequested(ENV, AFTER);
        verify(syncListener, never()).onBranchUpdated(any(), any(), any());
    }

    @Test
    void newBranchThatNoEnvironmentMapsToIsIgnored() throws Exception {
        new PushEventHandler(objectMapper, coordinator).handle(repoPayload("unmapped", ZERO, true));
        coordinator.handlePush(ProviderPushPayloads.giteaPush(
                objectMapper.readTree(repoPayload("unmapped", ZERO, false))).orElseThrow());
        coordinator.handlePush(ProviderPushPayloads.gitLabPush(
                objectMapper.readTree(repoPayload("unmapped", ZERO, false))).orElseThrow());

        verifyNoInteractions(syncListener);
    }
}
