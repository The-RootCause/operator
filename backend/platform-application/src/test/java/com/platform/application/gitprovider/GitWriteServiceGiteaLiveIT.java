package com.platform.application.gitprovider;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.sync.write.GitWriteService;
import com.platform.giteasync.GiteaProviderAdapter;
import com.platform.sync.git.GitProviderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Live, no-mocks proof that the actual composition this task built —
 * {@code GitChangeProposalService}'s real dependency, {@link GitWriteService}, resolving a real
 * {@link GiteaProviderAdapter} via {@link GitProviderRegistry} off a {@link GitRef}'s
 * {@link GitProvider#GITEA} — genuinely lands a branch + commit + pull request against a real git
 * host. This is the same integration {@code GitChangeProposalService} exercises (it builds exactly
 * this {@code GitRef} → {@code GitWriteService.proposeChange} call), stopping one layer short of a
 * full Spring/JPA/Postgres context only because that context brings in the entire persistence
 * layer for no additional coverage of the actual git-write logic this port exists for.
 *
 * <p>Requires the seeded local Gitea test harness (see {@code infra/CLAUDE.md}'s "Gitea" section)
 * reachable at {@code localhost:23001} with the {@code platform-bot}/{@code GITEA_ADMIN_PASSWORD}
 * credentials — bring it up with:
 * {@code cd infra && docker compose -p <your-project-name> up -d gitea gitea-init}. Gated behind
 * {@code GITEA_LIVE_TEST=true} (same convention {@code platform-gitea-sync}'s own
 * {@code GiteaProviderAdapterLiveIT} uses) so a plain {@code ./gradlew test} never requires Docker.
 */
@EnabledIfEnvironmentVariable(named = "GITEA_LIVE_TEST", matches = "true")
class GitWriteServiceGiteaLiveIT {

    private static final String BASE_URL = System.getProperty("gitea.baseUrl", "http://localhost:23001");
    private static final String USERNAME = "platform-bot";
    private static final String PASSWORD = System.getenv().getOrDefault("GITEA_ADMIN_PASSWORD",
            "dev-only-not-for-production-CHANGE-ME");
    private static final String OWNER = "platform-bot";
    private static final String REPO = "test-repo";

    private final GiteaProviderAdapter adapter = new GiteaProviderAdapter(BASE_URL, USERNAME, PASSWORD);
    private final GitWriteService gitWriteService = new GitWriteService(new GitProviderRegistry(List.of(adapter)));

    @Test
    void directWriteOnAnUnprotectedEnvironmentLandsARealCommitOnMain() {
        String path = "agents/live-it-" + UUID.randomUUID() + "/agent.yaml";

        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", path, null);
        GitWriteService.WriteResult result = gitWriteService.proposeChange(new GitWriteService.ProposeChangeCommand(
                target, "id: test\nname: Live IT Agent\n", null, false,
                "GitWriteServiceGiteaLiveIT: create " + path, UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.DirectCommitResult.class);

        // Independent confirmation via a fresh read through the same port (not just trusting the
        // write call's own return value) that the content genuinely landed on `main`.
        var readBack = adapter.getFileContent(new com.platform.sync.git.GitRepoRef(OWNER, REPO), path, "main");
        assertThat(readBack).isPresent();
        assertThat(readBack.get().content()).contains("Live IT Agent");
    }

    @Test
    void protectedEnvironmentWriteOpensARealPullRequestViaARealScratchBranch() {
        String path = "agents/live-it-pr-" + UUID.randomUUID() + "/agent.yaml";

        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", path, null);
        GitWriteService.WriteResult result = gitWriteService.proposeChange(new GitWriteService.ProposeChangeCommand(
                target, "id: test\nname: Live IT PR Agent\n", null, true,
                "GitWriteServiceGiteaLiveIT: create " + path + " via PR", UUID.randomUUID()));

        assertThat(result).isInstanceOf(GitWriteService.PullRequestResult.class);
        GitWriteService.PullRequestResult pr = (GitWriteService.PullRequestResult) result;
        assertThat(pr.branchName()).startsWith("sync/");
        assertThat(pr.prNumber()).isPositive();

        // Independent confirmation: the file exists on the scratch branch, NOT on main (it's a
        // real PR, not a direct commit) — read it back via the same real Gitea API.
        var onScratchBranch = adapter.getFileContent(new com.platform.sync.git.GitRepoRef(OWNER, REPO), path, pr.branchName());
        assertThat(onScratchBranch).isPresent();
        assertThat(onScratchBranch.get().content()).contains("Live IT PR Agent");

        var onMain = adapter.getFileContent(new com.platform.sync.git.GitRepoRef(OWNER, REPO), path, "main");
        assertThat(onMain).isEmpty();

        // Confirm via a completely independent HTTP call (bypassing GiteaProviderAdapter itself)
        // that the PR really exists in Gitea, using the same RestClient machinery but a fresh,
        // hand-built request rather than reusing adapter internals.
        RestClient rest = RestClient.builder()
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().setBasicAuth(USERNAME, PASSWORD);
                    return execution.execute(request, body);
                })
                .build();
        String prJson = rest.get()
                .uri(BASE_URL + "/api/v1/repos/" + OWNER + "/" + REPO + "/pulls/" + pr.prNumber())
                .retrieve()
                .body(String.class);
        assertThat(prJson).contains("\"number\":" + pr.prNumber());
        assertThat(prJson).contains(pr.branchName());
    }

    /**
     * The exact scenario the tool-delete bug fix targets: {@code ToolDefinitionWriter.deleteTool}
     * builds this same {@code GitRef} and calls {@code GitWriteService.deleteFile} through this same
     * orchestrator — this proves a delete on an unprotected environment lands a real commit removing
     * the file from `main` on a real git host, not just against an in-memory fake.
     */
    @Test
    void directDeleteOnAnUnprotectedEnvironmentRemovesTheFileViaARealCommit() {
        String path = "tools/live-it-delete-" + UUID.randomUUID() + "/tool.yaml";
        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", path, null);

        // Create it first via the same proposeChange path a real tool-create would use.
        GitWriteService.WriteResult created = gitWriteService.proposeChange(new GitWriteService.ProposeChangeCommand(
                target, "id: test\ndescription: to be deleted\n", null, false,
                "GitWriteServiceGiteaLiveIT: create " + path + " before delete", UUID.randomUUID()));
        assertThat(created).isInstanceOf(GitWriteService.DirectCommitResult.class);
        String createdBlobSha = ((GitWriteService.DirectCommitResult) created).newBlobSha();

        GitWriteService.WriteResult deleteResult = gitWriteService.deleteFile(new GitWriteService.DeleteChangeCommand(
                target, createdBlobSha, false, "GitWriteServiceGiteaLiveIT: delete " + path, UUID.randomUUID()));

        assertThat(deleteResult).isInstanceOf(GitWriteService.DirectCommitResult.class);

        // Independent confirmation via a fresh read through the same port that the file is
        // genuinely gone from `main`, not just that the call returned without error.
        var readBack = adapter.getFileContent(new com.platform.sync.git.GitRepoRef(OWNER, REPO), path, "main");
        assertThat(readBack).isEmpty();
    }
}
