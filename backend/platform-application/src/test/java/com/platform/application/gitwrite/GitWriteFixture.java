package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.AgentRelations;
import com.platform.application.agent.AgentRelationsService;
import com.platform.application.agent.ModelConfigRefResolver;
import com.platform.application.audit.AuditService;
import com.platform.application.definition.ProjectSettingsDefinitionType;
import com.platform.application.knowledge.KnowledgeBaseReindexResult;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.application.knowledge.KnowledgeVectorCleanupService;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.application.modelconnection.ModelRoleDefaults;
import com.platform.domain.GitProvider;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.WriteMode;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.ParsedEntity;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.write.GitWriteService;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The definition writers wired as plain units with every persistence/git-write collaborator mocked:
 * a git-backed (Gitea) environment {@link #ENV_ID} and, on demand, a gitless one
 * ({@link #stubGitlessEnvironmentAndProject}). Optional beans start absent (as in a plain unit test)
 * and can be supplied later through their {@link Provided} holders.
 */
final class GitWriteFixture {

    static final UUID ENV_ID = UUID.randomUUID();
    static final UUID PROJECT_ID = UUID.randomUUID();
    static final UUID ORG_ID = UUID.randomUUID();
    static final UUID GITLESS_ENV_ID = UUID.randomUUID();
    static final UUID GITLESS_PROJECT_ID = UUID.randomUUID();

    final AgentRepository agentRepository = mock(AgentRepository.class);
    final ToolRepository toolRepository = mock(ToolRepository.class);
    final EnvironmentRepository environmentRepository = mock(EnvironmentRepository.class);
    final ProjectRepository projectRepository = mock(ProjectRepository.class);
    final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    final GitWriteService gitWriteService = mock(GitWriteService.class);
    final KnowledgeBaseRepository knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
    final KbSourceRepository kbSourceRepository = mock(KbSourceRepository.class);
    final ModelConfigRepository modelConfigRepository = mock(ModelConfigRepository.class);
    final YamlEntitySerializer yamlEntitySerializer = mock(YamlEntitySerializer.class);
    final ConflictNotificationPort conflictNotificationPort = mock(ConflictNotificationPort.class);
    final AuditService auditService = mock(AuditService.class);
    final KnowledgeIngestionService knowledgeIngestionService = mock(KnowledgeIngestionService.class);
    final VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository = mock(VectorDatabaseConnectionRepository.class);
    final RerankerConnectionRepository rerankerConnectionRepository = mock(RerankerConnectionRepository.class);
    final ObjectMapper objectMapper = new ObjectMapper();

    final Provided<ModelConfigRefs> modelConfigRefs = new Provided<>();
    final Provided<ModelRoleDefaults> modelRoleDefaults = new Provided<>();
    final Provided<ModelConfigRefResolver> modelConfigRefResolver = new Provided<>();
    final Provided<SkillRepository> skillRepository = new Provided<>();
    final Provided<AgentRelationsService> agentRelationsService = new Provided<>();
    final Provided<FunctionRepository> functionRepository = new Provided<>();
    final Provided<KnowledgeVectorCleanupService> vectorCleanup = new Provided<>();
    final Provided<DeclarationChangeService> declarationChanges = new Provided<>();
    final Provided<ProjectSettingsDefinitionType> projectSettingsType = new Provided<>();

    final DefinitionWriteService writes;
    final AgentDefinitionWriter agents;
    final ToolDefinitionWriter tools;
    final KnowledgeBaseDefinitionWriter knowledgeBases;
    final FunctionDefinitionWriter functions;
    final AgentRelationsWriter agentRelations;
    final KnowledgeBaseSourcesWriter knowledgeBaseSources;
    final MainAgentProvisioner mainAgents;
    final GitChangeProposalService facade;

    GitWriteFixture() {
        when(modelConfigRepository.findByProjectId(any())).thenReturn(List.of());
        when(yamlEntitySerializer.toYaml(ArgumentMatchers.any(ParsedEntity.class))).thenReturn("id: fake-kb\n");
        when(yamlEntitySerializer.toYaml(ArgumentMatchers.<Map<String, Object>>any())).thenReturn("id: fake\n");
        when(knowledgeIngestionService.reindex(any(), any(), anyBoolean()))
                .thenReturn(new KnowledgeBaseReindexResult("completed", 1, 0, Instant.now(), List.of()));

        // Simulates real JPA save-assigns-id behavior for a brand-new (id == null) entity, and
        // simply echoes back an already-id'd entity on update — good enough for asserting on the
        // persisted field values without a real database.
        when(knowledgeBaseRepository.save(any(KnowledgeBaseEntity.class))).thenAnswer(invocation -> {
            KnowledgeBaseEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });
        when(agentRepository.save(any(AgentEntity.class))).thenAnswer(invocation -> {
            AgentEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });

        EnvironmentEntity environment = EnvironmentEntity.builder()
                .id(ENV_ID)
                .projectId(PROJECT_ID)
                .name("main")
                .branchName("main")
                .isDefault(true)
                .isProtected(false)
                .writeMode(WriteMode.DIRECT)
                .protectionLevel("NONE")
                .createdAt(Instant.now())
                .build();
        when(environmentRepository.findById(ENV_ID)).thenReturn(Optional.of(environment));
        when(environmentRepository.save(any(EnvironmentEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ProjectEntity project = ProjectEntity.builder()
                .id(PROJECT_ID)
                .organizationId(ORG_ID)
                .name("proj")
                .slug("proj")
                .gitProvider(GitProvider.GITEA)
                .githubRepoOwner("platform-bot")
                .githubRepoName("test-repo")
                .createdAt(Instant.now())
                .build();
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));

        writes = new DefinitionWriteService(environmentRepository, projectRepository, gitWriteService, conflictNotificationPort,
                auditService, objectMapper);
        DefinitionModelRefs modelRefs = new DefinitionModelRefs(modelConfigRefs);
        agents = new AgentDefinitionWriter(agentRepository, conversationRepository, modelConfigRepository, yamlEntitySerializer,
                objectMapper, writes, modelRefs, modelRoleDefaults, modelConfigRefResolver, skillRepository, agentRelationsService);
        tools = new ToolDefinitionWriter(toolRepository, yamlEntitySerializer, objectMapper, writes);
        knowledgeBases = new KnowledgeBaseDefinitionWriter(knowledgeBaseRepository, kbSourceRepository, modelConfigRepository,
                environmentRepository, vectorDatabaseConnectionRepository, rerankerConnectionRepository, knowledgeIngestionService,
                yamlEntitySerializer, objectMapper, writes, modelRefs, modelRoleDefaults, vectorCleanup);
        functions = new FunctionDefinitionWriter(functionRepository, yamlEntitySerializer, objectMapper, writes, modelRefs);
        agentRelations = new AgentRelationsWriter(agentRepository, objectMapper, writes, agents);
        knowledgeBaseSources = new KnowledgeBaseSourcesWriter(knowledgeBaseRepository, objectMapper, writes, knowledgeBases);
        mainAgents = new MainAgentProvisioner(agentRepository, environmentRepository, writes, agents, declarationChanges,
                projectSettingsType);
        facade = new GitChangeProposalService(agents, tools, knowledgeBases, functions, agentRelations, knowledgeBaseSources,
                mainAgents);
    }

    /** Shared gitless env/project fixture for every {@code *_gitless_*} test. */
    void stubGitlessEnvironmentAndProject() {
        EnvironmentEntity gitlessEnvironment = EnvironmentEntity.builder()
                .id(GITLESS_ENV_ID).projectId(GITLESS_PROJECT_ID).name("main").branchName("main")
                .isDefault(true).isProtected(false)
                .writeMode(WriteMode.DIRECT)
                .protectionLevel("NONE").createdAt(Instant.now()).build();
        when(environmentRepository.findById(GITLESS_ENV_ID)).thenReturn(Optional.of(gitlessEnvironment));
        ProjectEntity gitlessProject = ProjectEntity.builder()
                .id(GITLESS_PROJECT_ID).organizationId(ORG_ID).name("gitless").slug("gitless")
                .gitProvider(GitProvider.GITHUB).githubRepoOwner(null).githubRepoName(null)
                .createdAt(Instant.now()).build();
        when(projectRepository.findById(GITLESS_PROJECT_ID)).thenReturn(Optional.of(gitlessProject));
    }

    /** Marks {@link #ENV_ID} protected; every write and delete then opens pull request #9. */
    EnvironmentEntity protectEnvironment() {
        EnvironmentEntity environment = environmentRepository.findById(ENV_ID).orElseThrow();
        environment.setProtected(true);
        when(gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.PullRequestResult(9, "https://git.example.test/pr/9", "platform/x"));
        when(gitWriteService.deleteFile(any())).thenReturn(new GitWriteService.PullRequestResult(9, "https://git.example.test/pr/9", "platform/x"));
        return environment;
    }

    /** A synced agent of {@link #ENV_ID} (blob {@code blob-1}). */
    AgentEntity gitAgent() {
        UUID agentId = UUID.randomUUID();
        AgentEntity agent = AgentEntity.builder()
                .id(agentId).environmentId(ENV_ID).slug("desk").filePath("agents/desk/agent.yaml")
                .name("Desk").instructionsText("Help.").sourceBlobSha("blob-1")
                .syncStatus(SyncStatus.CLEAN).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(agentRepository.findById(agentId)).thenReturn(Optional.of(agent));
        return agent;
    }

    /** Supplies an {@link AgentRelationsService} mock reading {@code stored} for {@code agent}. */
    AgentRelationsService relationsMock(AgentEntity agent, AgentRelations stored) {
        AgentRelationsService relations = mock(AgentRelationsService.class);
        when(relations.read(agent)).thenReturn(stored);
        agentRelationsService.set(relations);
        return relations;
    }

    static AgentRelations storedRelations() {
        return new AgentRelations(
                Map.of("lookup-order", new LinkedHashMap<>(Map.of("descriptionOverride", "One order"))),
                Map.of("knowledge-base", new LinkedHashMap<>()),
                Map.of("billing", new LinkedHashMap<>(Map.of("can_delegate", true, "can_read_output", true,
                        "is_visible", true, "mode", "TRANSFER"))),
                true);
    }

    /** A synced knowledge base of {@link #ENV_ID} without sources (blob {@code kb-blob-1}). */
    KnowledgeBaseEntity gitKb(UUID kbId) {
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(ENV_ID).slug("docs").filePath("knowledge/docs/kb.yaml")
                .syncStatus(SyncStatus.CLEAN).sourceCommitSha("c1").sourceBlobSha("kb-blob-1").updatedAt(Instant.now())
                .build();
        when(knowledgeBaseRepository.findById(kbId)).thenReturn(Optional.of(kb));
        when(kbSourceRepository.findByKnowledgeBaseId(kbId)).thenReturn(List.of());
        return kb;
    }

    /** An optional bean: absent until {@link #set}, resolved on every use (like Spring's provider). */
    static final class Provided<T> implements ObjectProvider<T> {

        private T value;

        void set(T value) {
            this.value = value;
        }

        @Override
        public T getObject() {
            if (value == null) {
                throw new NoSuchBeanDefinitionException("not provided in this test");
            }
            return value;
        }

        @Override
        public T getIfAvailable() {
            return value;
        }

        @Override
        public T getIfUnique() {
            return value;
        }
    }
}
