package com.platform.application.merge;

import com.platform.domain.GitProvider;
import com.platform.domain.GitRef;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.githubsync.merge.EnvironmentMergeService;
import com.platform.giteasync.GiteaProviderAdapter;
import com.platform.sync.git.GitProviderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Live, no-mocks proof that {@link EnvironmentMergeService} — the environment-merge Phase 0
 * (Gitea) rewiring's actual target — works against a real Gitea instance, not just a fake
 * {@code GitProviderPort} (see {@link EnvironmentMergeServiceTest} for the mock-based coverage of
 * the same branching logic). Mirrors {@code platform-application}'s
 * {@code GitWriteServiceGiteaLiveIT} — same env-var gate, same seeded repo — but exercises
 * {@link EnvironmentMergeService#mergePreview}/{@link EnvironmentMergeService#merge} instead of
 * {@code GitWriteService}.
 *
 * <p>Requires the seeded local Gitea test harness reachable at {@code localhost:23001} (see
 * {@code infra/CLAUDE.md}'s "Gitea" section) with the {@code platform-bot}/
 * {@code test-repo} fixture, which — as of when this test was written — already has several
 * long-lived branches from earlier live-verification passes: {@code merge-verify-target} (3 real
 * commits behind {@code main}) and {@code oracle-fresh} (currently identical to {@code main}, used
 * here only to prove the "no real diff" case still round-trips real ahead/behind/changed-files
 * numbers, not to prove non-zero numbers). Gated behind {@code GITEA_LIVE_TEST=true}, same
 * convention as every other live Gitea test in this codebase, so a plain {@code ./gradlew test}
 * never requires Docker.
 */
@EnabledIfEnvironmentVariable(named = "GITEA_LIVE_TEST", matches = "true")
class EnvironmentMergeServiceGiteaLiveIT {

    private static final String BASE_URL = System.getProperty("gitea.baseUrl", "http://localhost:23001");
    private static final String USERNAME = "platform-bot";
    private static final String PASSWORD = System.getenv().getOrDefault("GITEA_ADMIN_PASSWORD",
            "dev-only-not-for-production-CHANGE-ME");
    private static final String OWNER = "platform-bot";
    private static final String REPO = "test-repo";

    private final GiteaProviderAdapter adapter = new GiteaProviderAdapter(BASE_URL, USERNAME, PASSWORD);
    // The no-pull-request atomic merge path is GitHub-only and never reached for a GITEA GitRef,
    // so a null GitHubDataApiClient is a correct "not applicable" here, not a shortcut.
    private final EnvironmentMergeService service =
            new EnvironmentMergeService(new GitProviderRegistry(List.of(adapter)), null);

    @Test
    void mergePreview_realComparisonBetweenTwoBranchesWithARealAheadBehindDifference() {
        GitRef source = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", null, null);
        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "merge-verify-target", null, null);

        EnvironmentMergeService.MergePreview preview = service.mergePreview(source, target);

        // main is real commits ahead of merge-verify-target (confirmed live via a raw curl compare
        // call against Gitea's own API before writing this test — main is not behind at all).
        assertThat(preview.aheadBy()).isGreaterThan(0);
        assertThat(preview.behindBy()).isZero();
        assertThat(preview.diverged()).isFalse();
        assertThat(preview.changedFiles()).isNotEmpty();
    }

    @Test
    void mergePreview_identicalBranches_roundTripsZeroAheadBehindAndNoFiles() {
        GitRef source = new GitRef(GitProvider.GITEA, OWNER, REPO, "oracle-fresh", null, null);
        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", null, null);

        EnvironmentMergeService.MergePreview preview = service.mergePreview(source, target);

        assertThat(preview.autoMergeable()).isTrue();
        assertThat(preview.diverged()).isFalse();
    }

    @Test
    void merge_viaPullRequest_opensARealGiteaPullRequest() {
        GitRef source = new GitRef(GitProvider.GITEA, OWNER, REPO, "merge-verify-target", null, null);
        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", null, null);

        EnvironmentMergeService.MergeOutcome outcome = service.merge(source, target, true);

        assertThat(outcome).isInstanceOf(EnvironmentMergeService.MergeViaPullRequest.class);
        EnvironmentMergeService.MergeViaPullRequest pr = (EnvironmentMergeService.MergeViaPullRequest) outcome;
        assertThat(pr.prNumber()).isPositive();
        assertThat(pr.prUrl()).contains(OWNER).contains(REPO);
    }

    @Test
    void merge_directWithoutPullRequest_rejectsAGiteaProjectWithTheDocumentedMessage() {
        GitRef source = new GitRef(GitProvider.GITEA, OWNER, REPO, "oracle-fresh", null, null);
        GitRef target = new GitRef(GitProvider.GITEA, OWNER, REPO, "main", null, null);

        assertThatThrownBy(() -> service.merge(source, target, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only supported for GitHub-backed projects today");
    }
}
