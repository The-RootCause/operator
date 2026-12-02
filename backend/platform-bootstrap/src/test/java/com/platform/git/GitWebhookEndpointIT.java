package com.platform.git;

import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.project.ProjectService;
import com.platform.application.project.ProjectSummary;
import com.platform.domain.GitProvider;
import com.platform.githubsync.app.GitHubInstallationResolver;
import com.platform.sync.webhook.EnvironmentLookup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /api/v1/projects/{projectId}/git-webhook}: ADMIN only (403 for a member), 400 for a
 * GitHub or gitless project, 200 with the outcome for a Gitea project. The callback base URL is
 * blank here, so nothing ever reaches a git host (the result says registration is disabled).
 * Also: the pushed-repo -> project/environment lookups run as indexed, case-insensitive queries
 * against the real schema (V13_3).
 */
@Testcontainers
@SpringBootTest(properties = "platform.git-webhooks.callback-base-url=")
@AutoConfigureMockMvc
class GitWebhookEndpointIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired MockMvc mvc;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired ProjectService projects;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired EnvironmentLookup environmentLookup;
    @Autowired GitHubInstallationResolver installationResolver;
    @Autowired JdbcTemplate jdbc;

    private PlatformUser owner;
    private PlatformUser member;
    private OrganizationSummary org;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("owner-" + suffix, "owner-" + suffix + "@example.test", "Owner", "pw-owner", true);
        member = users.createUser("member-" + suffix, "member-" + suffix + "@example.test", "Member", "pw-member", true);
        org = orgs.create("Org " + suffix, "org-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);
    }

    private RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    private ProjectSummary project(GitProvider provider, String repoName) {
        String slug = "p-" + UUID.randomUUID().toString().substring(0, 8);
        return projects.create(org.id(), slug, slug, provider, repoName == null ? null : "example-org", repoName,
                null, owner.id().toString());
    }

    @Test
    void adminGetsTheOutcomeMemberIsForbidden() throws Exception {
        ProjectSummary gitea = project(GitProvider.GITEA, "agents");

        mvc.perform(post("/api/v1/projects/" + gitea.id() + "/git-webhook").with(as(member)).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/projects/" + gitea.id() + "/git-webhook").with(as(owner)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registered").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void gitHubAndGitlessProjectsAre400() throws Exception {
        ProjectSummary github = project(GitProvider.GITHUB, "agents");
        ProjectSummary gitless = project(GitProvider.GITEA, null);

        mvc.perform(post("/api/v1/projects/" + github.id() + "/git-webhook").with(as(owner)).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/projects/" + gitless.id() + "/git-webhook").with(as(owner)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    /** Project admin endpoint living next to the webhook one: the upload blob GC dry run. */
    @Test
    void uploadBlobGcReportIsAdminOnlyAndADryRun() throws Exception {
        ProjectSummary gitless = project(GitProvider.GITEA, null);
        String path = "/api/v1/projects/" + gitless.id() + "/upload-blobs/gc-report";

        mvc.perform(get(path).with(as(member)))
                .andExpect(status().isForbidden());
        mvc.perform(get(path).with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(gitless.id().toString()))
                .andExpect(jsonPath("$.blobs").value(0))
                .andExpect(jsonPath("$.deleted").value(false));
    }

    @Test
    void pushedRepoResolvesToItsEnvironmentsByIndexedCaseInsensitiveQuery() {
        String repo = "repo-" + UUID.randomUUID().toString().substring(0, 8);
        UUID giteaProject = insertProject(GitProvider.GITEA, "Example-Org", repo, null);
        UUID githubProject = insertProject(GitProvider.GITHUB, "example-org", repo, 4242L);
        insertProject(GitProvider.GITEA, "other-org", repo, null);
        UUID giteaMain = insertEnvironment(giteaProject, "main");
        insertEnvironment(giteaProject, "staging");
        UUID githubMain = insertEnvironment(githubProject, "main");

        assertThat(environmentLookup.findEnvironmentIds(GitProvider.GITEA, "example-org", repo.toUpperCase(), "main"))
                .containsExactly(giteaMain);
        assertThat(environmentLookup.findEnvironmentIds(GitProvider.GITHUB, "EXAMPLE-ORG", repo, "main"))
                .containsExactly(githubMain);
        assertThat(environmentLookup.findEnvironmentIds(GitProvider.GITLAB, "example-org", repo, "main")).isEmpty();
        assertThat(environmentLookup.findEnvironmentIds(GitProvider.GITEA, "example-org", repo, "missing")).isEmpty();
        assertThat(environmentLookup.findEnvironmentIds(GitProvider.GITEA, null, repo, "main")).isEmpty();

        assertThat(installationResolver.resolve("Example-Org", repo))
                .map(GitHubInstallationResolver.InstallationLookup::installationId).contains(4242L);
        assertThat(installationResolver.findOrganizationIdByInstallationId(4242L)).contains(org.id());

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE tablename = 'projects'", String.class);
        assertThat(indexes).contains("idx_projects_repo_lookup", "idx_projects_github_installation_id");
    }

    private UUID insertProject(GitProvider provider, String owner, String repo, Long installationId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug, git_provider, github_repo_owner, github_repo_name,"
                        + " github_installation_id) VALUES (?, ?, 'P', ?, ?, ?, ?, ?)",
                id, org.id(), "p-" + id.toString().substring(0, 8), provider.name(), owner, repo, installationId);
        return id;
    }

    private UUID insertEnvironment(UUID projectId, String branch) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, ?, ?, ?)",
                id, projectId, branch, branch, "main".equals(branch));
        return id;
    }
}
