package com.platform.application.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.definition.DefinitionRepositories;
import com.platform.application.definition.DefinitionTypesFixture;
import com.platform.application.definition.SkillDefinitionType;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.GitProvider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantId;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SkillEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.ParsedSkill;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.write.GitWriteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Skills library service: validation, slug immutability, audit org, git (commit / PR) and gitless writes, tool gaps. */
class SkillServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ENV = UUID.randomUUID();

    private final ObjectMapper json = new ObjectMapper();
    private SkillRepository skills;
    private ProjectRepository projects;
    private AgentRepository agents;
    private AgentToolGrantRepository grants;
    private ToolRepository tools;
    private GitWriteService git;
    private AuditService audit;
    private SkillService service;
    private SkillDefinitionType skillType;
    private EnvironmentEntity environment;
    private final Map<UUID, SkillEntity> store = new HashMap<>();

    @BeforeEach
    void setUp() {
        skills = mock(SkillRepository.class);
        projects = mock(ProjectRepository.class);
        agents = mock(AgentRepository.class);
        grants = mock(AgentToolGrantRepository.class);
        tools = mock(ToolRepository.class);
        git = mock(GitWriteService.class);
        // A gitless project writes its virtual repository through the same GitWriteService.
        when(git.proposeFiles(any())).thenReturn(new GitWriteService.DirectCommitResult("head-0", "blob-0"));
        audit = mock(AuditService.class);
        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        environment = EnvironmentEntity.builder().id(ENV).projectId(PROJECT).branchName("main").isProtected(false).build();
        when(environments.findById(ENV)).thenReturn(Optional.of(environment));
        gitless();
        when(skills.save(any(SkillEntity.class))).thenAnswer(i -> {
            SkillEntity s = i.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            store.put(s.getId(), s);
            return s;
        });
        when(skills.findById(any())).thenAnswer(i -> Optional.ofNullable(store.get((UUID) i.getArgument(0))));
        when(skills.findByEnvironmentIdAndSlug(eq(ENV), any())).thenAnswer(i -> store.values().stream()
                .filter(s -> s.getSlug().equals(i.getArgument(1))).findFirst());
        DefinitionRepositories repos = DefinitionTypesFixture.repos(null, null, null, null, null, skills, null, null, null, environments,
                null, null, json);
        skillType = new SkillDefinitionType(repos);
        service = new SkillService(skills, environments, projects, agents, grants, tools, skillType, new YamlEntitySerializer(), git,
                mock(ConflictNotificationPort.class), audit, json);
    }

    private void gitless() {
        when(projects.findById(PROJECT)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).organizationId(ORG)
                .gitProvider(GitProvider.GITHUB).build()));
    }

    private void gitBacked() {
        when(projects.findById(PROJECT)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).organizationId(ORG)
                .gitProvider(GitProvider.GITEA).githubRepoOwner("team").githubRepoName("agents").build()));
    }

    private static SkillViews.SkillWriteRequest request(String slug, String body, List<SkillViews.SkillReference> refs) {
        return new SkillViews.SkillWriteRequest(slug, "Refund policy", "Use for refund questions.", body,
                List.of("lookup-order"), Map.of("license", "internal"), refs);
    }

    @Test
    void validationListsEveryIssue() {
        SkillViews.ValidationResult result = service.validate(ENV, null, new SkillViews.SkillWriteRequest(
                "Bad Slug", " ", null, "", List.of("ok", "bad tool!"), Map.of("name", "x"),
                List.of(new SkillViews.SkillReference("notes.txt", "x"), new SkillViews.SkillReference("a.md", "y"),
                        new SkillViews.SkillReference("a.md", "z"))));
        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).extracting(SkillViews.SkillIssue::path).contains("slug", "name", "description", "body",
                "allowedTools[1]", "frontmatter.name", "references[0].name", "references[2].name");
    }

    @Test
    void validateParsesASkillDocument() {
        String doc = "---\nname: Refund Policy\ndescription: Use for refunds.\nallowed-tools: lookup-order\nlicense: internal\n---\nSteps with {{x}}.\n";
        SkillViews.ValidationResult result = service.validate(ENV, doc, null);
        assertThat(result.valid()).isTrue();
        assertThat(result.skill().slug()).isEqualTo("refund-policy");
        assertThat(result.skill().description()).isEqualTo("Use for refunds.");
        assertThat(result.skill().body()).isEqualTo("Steps with {{x}}.\n");
        assertThat(result.skill().frontmatter()).containsEntry("license", "internal");
        assertThat(service.validate(ENV, "no frontmatter", null).errors()).extracting(SkillViews.SkillIssue::path).containsExactly("document");
    }

    @Test
    void gitlessCreateAuditsWithTheOrganisationAndSlugIsImmutable() {
        SkillService.Created created = service.create(ENV, request("refund-policy", "Steps", List.of()), "user-1");

        assertThat(created.change()).isInstanceOf(ChangeProposalResult.DirectCommit.class);
        SkillEntity row = store.get(created.id());
        assertThat(row.getSyncStatus()).isEqualTo(SyncStatus.CLEAN);
        assertThat(row.getFilePath()).isEqualTo("skills/refund-policy/SKILL.md");
        verify(audit).record(eq(ActorType.USER), eq("user-1"), eq("skill.change.committed"), eq("skill"), eq(created.id()),
                any(), any(), any(), any(), eq(ORG), eq(PROJECT), eq(ENV));
        // The virtual repository is written through the same path as a git host, never as a pull request.
        verify(git).proposeFiles(org.mockito.ArgumentMatchers.argThat(c -> c.primary().provider() == GitProvider.GITLESS && !c.protectedEnvironment()));

        assertThatThrownBy(() -> service.create(ENV, request("refund-policy", "Again", List.of()), "user-1"))
                .isInstanceOf(FieldConflictException.class);
        assertThatThrownBy(() -> service.change(ENV, created.id(), request("other-slug", "x", List.of()), null, "user-1"))
                .isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> service.create(ENV, request("x", "", List.of()), "user-1")).isInstanceOf(SkillInvalidException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void gitCreateWritesSkillAndReferencesInOneChange() {
        gitBacked();
        when(git.proposeFiles(any())).thenReturn(new GitWriteService.DirectCommitResult("c1", "b1"));

        SkillService.Created created = service.create(ENV, request("refund-policy", "Steps",
                List.of(new SkillViews.SkillReference("windows.md", "30 days"))), "user-1");

        ArgumentCaptor<GitWriteService.FilesChangeCommand> command = ArgumentCaptor.forClass(GitWriteService.FilesChangeCommand.class);
        verify(git).proposeFiles(command.capture());
        assertThat(command.getValue().files().keySet())
                .containsExactly("skills/refund-policy/SKILL.md", "skills/refund-policy/references/windows.md");
        assertThat(command.getValue().files().get("skills/refund-policy/SKILL.md"))
                .contains("id: " + created.id()).contains("allowed-tools: lookup-order").endsWith("Steps");
        assertThat(command.getValue().baseBlobSha()).isNull();
        SkillEntity row = store.get(created.id());
        assertThat(row.getSourceBlobSha()).isEqualTo("b1");
        assertThat(row.getSyncStatus()).isEqualTo(SyncStatus.CLEAN);
    }

    @Test
    void gitChangeViaPullRequestKeepsTheServedSkillAndRemovesDroppedReferences() {
        gitBacked();
        SkillEntity existing = SkillEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("refund-policy")
                .filePath("skills/refund-policy/SKILL.md").name("Refund policy").description("Old").body("Old steps")
                .allowedTools(json.createArrayNode()).frontmatter(json.createObjectNode())
                .referenceFiles(json.createObjectNode().put("old.md", "x")).sourceBlobSha("b1").syncStatus(SyncStatus.CLEAN)
                .updatedAt(Instant.now()).build();
        store.put(existing.getId(), existing);
        when(git.proposeFiles(any())).thenReturn(new GitWriteService.PullRequestResult(3, "https://git.example.test/pr/3", "sync/x"));

        ChangeProposalResult result = service.change(ENV, existing.getId(), request(null, "New steps", List.of()), "b1", "user-1");

        assertThat(result).isInstanceOf(ChangeProposalResult.PullRequest.class);
        ArgumentCaptor<GitWriteService.FilesChangeCommand> command = ArgumentCaptor.forClass(GitWriteService.FilesChangeCommand.class);
        verify(git).proposeFiles(command.capture());
        assertThat(command.getValue().deletePaths()).containsExactly("skills/refund-policy/references/old.md");
        assertThat(command.getValue().baseBlobSha()).isEqualTo("b1");
        assertThat(existing.getBody()).isEqualTo("Old steps");
        assertThat(existing.getPendingPrUrl()).isEqualTo("https://git.example.test/pr/3");
        assertThat(existing.getSyncStatus()).isEqualTo(SyncStatus.DIRTY);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangeThatOmitsFrontmatterReferencesAndToolsKeepsTheStoredOnes() {
        gitBacked();
        SkillEntity existing = SkillEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("refund-policy")
                .filePath("skills/refund-policy/SKILL.md").name("Refund policy").description("Old").body("Old steps")
                .allowedTools(json.createArrayNode().add("lookup-order"))
                .frontmatter(json.createObjectNode().put("license", "internal"))
                .referenceFiles(json.createObjectNode().put("windows.md", "30 days")).sourceBlobSha("b1")
                .syncStatus(SyncStatus.CLEAN).updatedAt(Instant.now()).build();
        store.put(existing.getId(), existing);
        when(git.proposeFiles(any())).thenReturn(new GitWriteService.DirectCommitResult("c2", "b2"));

        ChangeProposalResult result = service.change(ENV, existing.getId(), new SkillViews.SkillWriteRequest(
                null, "Refund policy", "Use for refund questions.", "New steps", null, null, null), "b1", "user-1");

        assertThat(result).isInstanceOf(ChangeProposalResult.DirectCommit.class);
        ArgumentCaptor<GitWriteService.FilesChangeCommand> command = ArgumentCaptor.forClass(GitWriteService.FilesChangeCommand.class);
        verify(git).proposeFiles(command.capture());
        assertThat(command.getValue().deletePaths()).isEmpty();
        assertThat(command.getValue().files()).containsEntry("skills/refund-policy/references/windows.md", "30 days");
        assertThat(command.getValue().files().get("skills/refund-policy/SKILL.md"))
                .contains("license: internal").contains("allowed-tools: lookup-order").endsWith("New steps");
        assertThat(existing.getFrontmatter().path("license").asText()).isEqualTo("internal");
        assertThat(SkillDefinitionType.references(existing)).containsEntry("windows.md", "30 days");
    }

    @Test
    void toolGapsAndAgentSkills() throws Exception {
        SkillService.Created created = service.create(ENV, request("refund-policy", "Steps", List.of()), "user-1");
        AgentEntity agent = AgentEntity.builder().id(UUID.randomUUID()).environmentId(ENV).slug("desk").name("Desk")
                .runtimeOptions(json.readTree("{\"skills\":[\"refund-policy\",\"missing-skill\",{\"name\":\"tone\",\"description\":\"d\",\"content\":\"c\"}]}"))
                .build();
        when(agents.findByEnvironmentId(ENV)).thenReturn(List.of(agent));
        when(agents.findById(agent.getId())).thenReturn(Optional.of(agent));
        when(grants.findById_AgentId(agent.getId())).thenReturn(List.of());
        when(tools.findAllById(any())).thenReturn(List.of());

        assertThat(service.toolGaps(ENV, created.id())).singleElement()
                .satisfies(g -> assertThat(g.missingTools()).containsExactly("lookup-order"));
        assertThat(service.agentSkills(ENV, agent.getId())).extracting(SkillViews.AgentSkillView::ref, SkillViews.AgentSkillView::found)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("refund-policy", true),
                        org.assertj.core.groups.Tuple.tuple("missing-skill", false),
                        org.assertj.core.groups.Tuple.tuple("inline:tone", true));

        UUID toolId = UUID.randomUUID();
        when(grants.findById_AgentId(agent.getId())).thenReturn(List.of(AgentToolGrantEntity.builder()
                .id(new AgentToolGrantId(agent.getId(), toolId)).build()));
        when(tools.findAllById(any())).thenReturn(List.of(ToolEntity.builder().id(toolId).slug("lookup-order").build()));
        assertThat(service.toolGaps(ENV, created.id())).isEmpty();
    }

    @Test
    void syncedSkillRoundTripsThroughTheIndex() {
        ParsedSkill parsed = new ParsedSkill("5b0f0000-0000-0000-0000-000000000001", "skills/tone/SKILL.md", "blob-1", "tone",
                "Tone", "Voice and tone", List.of("search"), Map.of("license", "internal"), "Be kind. {{x}}",
                Map.of("examples.md", "Hi!"));
        skillType.upsert(ENV, parsed, "sha-1");
        SkillEntity row = store.values().iterator().next();
        assertThat(row.getSourceBlobSha()).isEqualTo("blob-1");
        ParsedSkill back = skillType.toParsed(row, parsed.id());
        assertThat(back).usingRecursiveComparison().ignoringFields("blobSha").isEqualTo(parsed);
    }
}
