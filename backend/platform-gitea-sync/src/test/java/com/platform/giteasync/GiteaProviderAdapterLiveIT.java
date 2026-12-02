package com.platform.giteasync;

import com.platform.domain.GitProvider;
import com.platform.sync.git.GitChangeRequestRef;
import com.platform.sync.git.GitCommitResult;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live end-to-end test of {@link GiteaProviderAdapter} against a REAL, running, seeded Gitea
 * instance — no mocks. Requires the {@code gitea}/{@code gitea-init} services from
 * {@code infra/docker-compose.yml} to be up and healthy first, e.g.:
 *
 * <pre>
 *   cd infra
 *   docker compose -p platform-gitea-verify up -d gitea gitea-init
 * </pre>
 *
 * <p>Only runs when {@code GITEA_LIVE_TEST=true} is set in the environment — never part of the
 * default {@code ./gradlew test} run, since it needs a real external service. Point it at a
 * different host/port/credentials via {@code GITEA_BASE_URL}/{@code GITEA_ADMIN_USERNAME}/
 * {@code GITEA_ADMIN_PASSWORD} (defaults match {@code infra/docker-compose.yml}'s published port
 * 3001 and {@code infra/.env.example}'s seeded credentials).
 */
@EnabledIfEnvironmentVariable(named = "GITEA_LIVE_TEST", matches = "true")
class GiteaProviderAdapterLiveIT {

    private static final String BASE_URL = System.getenv().getOrDefault("GITEA_BASE_URL", "http://localhost:23001");
    private static final String USERNAME = System.getenv().getOrDefault("GITEA_ADMIN_USERNAME", "platform-bot");
    private static final String PASSWORD = System.getenv().getOrDefault("GITEA_ADMIN_PASSWORD",
            "dev-only-not-for-production-CHANGE-ME");
    private static final GitRepoRef REPO = new GitRepoRef(USERNAME, "test-repo");

    private final GiteaProviderAdapter adapter = new GiteaProviderAdapter(BASE_URL, USERNAME, PASSWORD);

    @Test
    void provider_isGitea() {
        assertEquals(GitProvider.GITEA, adapter.provider());
    }

    @Test
    void getFileContent_readsTheSeededReadme() {
        Optional<GitFileContent> content = adapter.getFileContent(REPO, "README.md", "main");

        assertTrue(content.isPresent(), "expected the seeded README.md to exist on main");
        assertTrue(content.get().content().contains("test-repo"),
                "expected real seeded README content, got: " + content.get().content());
        assertNotNull(content.get().contentSha());
    }

    @Test
    void getFileContent_returnsEmptyForMissingFile() {
        Optional<GitFileContent> content = adapter.getFileContent(REPO, "does-not-exist.txt", "main");

        assertTrue(content.isEmpty());
    }

    @Test
    void writeFileDirect_thenReadBack_seesTheNewContent() {
        String path = "live-test/direct-" + UUID.randomUUID() + ".txt";
        String body = "written directly by GiteaProviderAdapterLiveIT";

        GitCommitResult result = adapter.writeFileDirect(REPO, path, "main", body, null, "test: direct write");

        assertNotNull(result.commitSha());
        assertNotNull(result.contentSha());

        Optional<GitFileContent> readBack = adapter.getFileContent(REPO, path, "main");
        assertTrue(readBack.isPresent());
        assertEquals(body, readBack.get().content());
        assertEquals(result.contentSha(), readBack.get().contentSha());
    }

    @Test
    void fullChangeRequestFlow_branchThenCommitThenPullRequest_landsForReal() {
        String branchName = "sync/live-it-" + UUID.randomUUID().toString().substring(0, 8);
        String path = "live-test/pr-flow-" + UUID.randomUUID() + ".txt";
        String body = "written on a scratch branch by GiteaProviderAdapterLiveIT";

        String tipSha = adapter.createBranch(REPO, branchName, "main");
        assertNotNull(tipSha);
        assertTrue(tipSha.length() >= 7, "expected a real commit sha, got: " + tipSha);

        GitCommitResult commit = adapter.commitFileToBranch(
                REPO, branchName, path, body, null, "test: commit to scratch branch");
        assertNotNull(commit.commitSha());
        assertNotNull(commit.contentSha());

        // The file must exist on the scratch branch...
        Optional<GitFileContent> onBranch = adapter.getFileContent(REPO, path, branchName);
        assertTrue(onBranch.isPresent(), "expected the committed file to exist on " + branchName);
        assertEquals(body, onBranch.get().content());
        // ...but not yet on main (proves the write really landed on the scratch branch, not main).
        Optional<GitFileContent> onMain = adapter.getFileContent(REPO, path, "main");
        assertTrue(onMain.isEmpty(), "file should not exist on main before the PR is merged");

        GitChangeRequestRef pr = adapter.openChangeRequest(
                REPO, branchName, "main", "Live IT: " + branchName, "Opened by GiteaProviderAdapterLiveIT");

        assertNotNull(pr.id());
        assertTrue(Integer.parseInt(pr.id()) > 0, "expected a real decimal PR number, got: " + pr.id());
        assertTrue(pr.url().contains(branchName) || pr.url().contains("pulls"),
                "expected a real PR URL, got: " + pr.url());
        assertEquals(branchName, pr.sourceBranch());
    }

    @Test
    void deleteFile_removesARealFileViaARealCommit() {
        String path = "live-test/delete-" + UUID.randomUUID() + ".txt";
        GitCommitResult created = adapter.writeFileDirect(REPO, path, "main", "to be deleted", null, "test: create before delete");
        assertNotNull(created.contentSha());
        assertTrue(adapter.getFileContent(REPO, path, "main").isPresent(), "expected the file to exist right after creation");

        GitCommitResult deleteResult = adapter.deleteFile(REPO, path, "main", created.contentSha(), "test: delete via GiteaProviderAdapterLiveIT");

        assertNotNull(deleteResult.commitSha());
        Optional<GitFileContent> afterDelete = adapter.getFileContent(REPO, path, "main");
        assertTrue(afterDelete.isEmpty(), "expected the file to be gone from main after delete");
    }
}
