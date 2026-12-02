package com.platform.sync.diff;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ConflictKind;
import com.platform.sync.ConflictNotification;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.ParsedAgent;
import com.platform.sync.ParsedEntity;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SemanticDiffService} rewired off {@link GitProviderRegistry}: {@link
 * SemanticDiffService#diff} now resolves a {@link GitProviderPort} per the target's {@link
 * GitRef#provider()} and snapshots each tree (merge-base/source/target) via {@link
 * GitProviderPort#listTrackedFiles}/{@link GitProviderPort#getFileContent} at the given commit sha
 * — no more direct {@code GitHubDataApiClient}/{@code GHTree} dependency. Exercised here against a
 * Gitea-provider {@link GitRef} specifically (the semantic-diff engine used to be reachable only
 * for GitHub) to prove the rewiring, not just re-prove the pre-existing conflict-detection logic.
 */
class SemanticDiffServiceTest {

    private static final UUID ENVIRONMENT_ID = UUID.randomUUID();
    private static final GitRepoRef REPO = new GitRepoRef("platform-bot", "test-repo");

    @Test
    void deletedOnSourceButEditedOnTarget_raisesASemanticConflict_forAGiteaBackedProject() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITEA);
        // Base: entity "agent-1" exists at agents/oracle/agent.yaml, blob "b0".
        port.putFile("base-sha", "agents/oracle/agent.yaml", "agent-1", "b0");
        // Source: the file is gone entirely (deleted).
        port.trees.put("source-sha", Map.of());
        // Target: same entity, edited (blob changed to "b1").
        port.putFile("target-sha", "agents/oracle/agent.yaml", "agent-1", "b1");

        RecordingConflictNotificationPort notificationPort = new RecordingConflictNotificationPort();
        SemanticDiffService service = new SemanticDiffService(
                new GitProviderRegistry(List.of(port)), new FakeConfigFileParser(), notificationPort);

        GitRef source = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "feature", null, "source-sha");
        GitRef target = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "main", null, "target-sha");

        List<ConflictNotification> findings = service.diff(ENVIRONMENT_ID, source, target, "base-sha");

        assertThat(findings).hasSize(1);
        ConflictNotification finding = findings.get(0);
        assertThat(finding.kind()).isEqualTo(ConflictKind.SEMANTIC_CONFLICT);
        assertThat(finding.entityType()).isEqualTo("agent");
        assertThat(finding.baseSha()).isEqualTo("b0");
        assertThat(finding.oursSha()).isNull();
        assertThat(finding.theirsSha()).isEqualTo("b1");
        assertThat(notificationPort.notified).containsExactlyElementsOf(findings);
    }

    @Test
    void noDivergenceBetweenTrees_noConflictsRaised() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITEA);
        port.putFile("base-sha", "agents/oracle/agent.yaml", "agent-1", "b0");
        port.putFile("source-sha", "agents/oracle/agent.yaml", "agent-1", "b0");
        port.putFile("target-sha", "agents/oracle/agent.yaml", "agent-1", "b0");

        RecordingConflictNotificationPort notificationPort = new RecordingConflictNotificationPort();
        SemanticDiffService service = new SemanticDiffService(
                new GitProviderRegistry(List.of(port)), new FakeConfigFileParser(), notificationPort);

        GitRef source = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "feature", null, "source-sha");
        GitRef target = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "main", null, "target-sha");

        List<ConflictNotification> findings = service.diff(ENVIRONMENT_ID, source, target, "base-sha");

        assertThat(findings).isEmpty();
        assertThat(notificationPort.notified).isEmpty();
    }

    @Test
    void nonConfigFilePaths_areFilteredOutOfTheTreeSnapshot() {
        FakeGitProviderPort port = new FakeGitProviderPort(GitProvider.GITEA);
        port.putFile("base-sha", "agents/oracle/agent.yaml", "agent-1", "b0");
        port.trees.get("base-sha").put("README.md", new GitFileContent("not a tracked config file", "readme-sha"));
        port.putFile("source-sha", "agents/oracle/agent.yaml", "agent-1", "b0");
        port.putFile("target-sha", "agents/oracle/agent.yaml", "agent-1", "b0");

        RecordingConflictNotificationPort notificationPort = new RecordingConflictNotificationPort();
        SemanticDiffService service = new SemanticDiffService(
                new GitProviderRegistry(List.of(port)), new FakeConfigFileParser(), notificationPort);

        GitRef source = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "feature", null, "source-sha");
        GitRef target = new GitRef(GitProvider.GITEA, "platform-bot", "test-repo", "main", null, "target-sha");

        // Would throw if the fake parser (which only understands the "id|blob" format) were ever
        // handed README.md's content — proves the isConfigFilePath filter really ran.
        List<ConflictNotification> findings = service.diff(ENVIRONMENT_ID, source, target, "base-sha");

        assertThat(findings).isEmpty();
    }

    /** Content format this fake parser understands: {@code "<id>|<blobSha>"}. */
    private static final class FakeConfigFileParser implements ConfigFileParser {
        @Override
        public ParsedEntity parse(String filePath, String yamlContent) {
            String[] parts = yamlContent.split("\\|", 2);
            String id = parts[0];
            String blobSha = parts[1];
            return new ParsedAgent(id, filePath, blobSha, "slug", "name", "desc", "instructions",
                    null, List.of(), List.of(), List.of(), null, null, null, null, null, null, null);
        }
    }

    private static final class RecordingConflictNotificationPort implements ConflictNotificationPort {
        final List<ConflictNotification> notified = new ArrayList<>();

        @Override
        public void notifyConflict(ConflictNotification notification) {
            notified.add(notification);
        }
    }

    /** In-memory {@link GitProviderPort}: a map of commit sha -&gt; (path -&gt; {@link GitFileContent}). */
    private static final class FakeGitProviderPort implements GitProviderPort {
        private final GitProvider provider;
        final Map<String, Map<String, GitFileContent>> trees = new HashMap<>();

        private FakeGitProviderPort(GitProvider provider) {
            this.provider = provider;
        }

        void putFile(String sha, String path, String id, String blobSha) {
            trees.computeIfAbsent(sha, ignored -> new HashMap<>()).put(path, new GitFileContent(id + "|" + blobSha, blobSha));
        }

        @Override
        public GitProvider provider() {
            return provider;
        }

        @Override
        public Optional<GitFileContent> getFileContent(GitRepoRef repo, String path, String branch) {
            return Optional.ofNullable(trees.getOrDefault(branch, Map.of()).get(path));
        }

        @Override
        public List<String> listTrackedFiles(GitRepoRef repo, String branch) {
            return List.copyOf(trees.getOrDefault(branch, Map.of()).keySet());
        }

        @Override
        public Optional<String> branchHeadCommitSha(GitRepoRef repo, String branch) {
            return Optional.of(branch);
        }

        @Override
        public GitCommitResult writeFileDirect(GitRepoRef repo, String path, String branch, String content,
                                                String baseContentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public String createBranch(GitRepoRef repo, String newBranch, String fromBranch) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public GitCommitResult commitFileToBranch(GitRepoRef repo, String branch, String path, String content,
                                                   String baseContentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public GitChangeRequestRef openChangeRequest(GitRepoRef repo, String sourceBranch, String targetBranch,
                                                      String title, String description) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public GitProviderPort.GitCompareResult compareRefs(GitRepoRef repo, String base, String head) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public GitCommitResult deleteFile(GitRepoRef repo, String path, String branch, String contentSha, String commitMessage) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public Optional<String> getBlobContent(GitRepoRef repo, String blobSha) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }

        @Override
        public Optional<GitProviderPort.GitCommitInfo> findCommitForBlob(
                GitRepoRef repo, String branch, String path, String blobSha) {
            throw new UnsupportedOperationException("not exercised by SemanticDiffServiceTest");
        }
    }
}
