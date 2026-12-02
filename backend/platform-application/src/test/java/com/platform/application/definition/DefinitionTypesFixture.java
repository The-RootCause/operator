package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.TestProviders;
import com.platform.application.agent.AgentRelationsService;
import com.platform.application.knowledge.KbSourceReconciler;
import com.platform.application.knowledge.KbUploadStorageService;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.Mockito.mock;

/** Builds the real definition types over (mocked) repositories for unit tests; a null argument becomes a fresh mock. */
public final class DefinitionTypesFixture {

    private DefinitionTypesFixture() {
    }

    public static DefinitionRepositories repos(AgentRepository agents, ToolRepository tools, KnowledgeBaseRepository kbs,
                                               KbSourceRepository kbSources, FunctionRepository functions,
                                               AgentToolGrantRepository grants, AgentKnowledgeBaseLinkRepository links,
                                               AgentSubagentEdgeRepository edges, EnvironmentRepository environments,
                                               KbUploadStorageService uploads, Object unusedRelations, ObjectMapper objectMapper) {
        return repos(agents, tools, kbs, kbSources, functions, null, grants, links, edges, environments, uploads, unusedRelations, objectMapper);
    }

    public static DefinitionRepositories repos(AgentRepository agents, ToolRepository tools, KnowledgeBaseRepository kbs,
                                               KbSourceRepository kbSources, FunctionRepository functions,
                                               com.platform.persistence.jpa.repository.SkillRepository skills,
                                               AgentToolGrantRepository grants, AgentKnowledgeBaseLinkRepository links,
                                               AgentSubagentEdgeRepository edges, EnvironmentRepository environments,
                                               KbUploadStorageService uploads, Object unusedRelations, ObjectMapper objectMapper) {
        return repos(agents, tools, kbs, kbSources, functions, skills, grants, links, edges, environments, uploads, objectMapper,
                TestProviders.empty(), TestProviders.empty(), TestProviders.empty());
    }

    /** As above, with the optional services the definition types use (empty providers = absent beans). */
    public static DefinitionRepositories repos(AgentRepository agents, ToolRepository tools, KnowledgeBaseRepository kbs,
                                               KbSourceRepository kbSources, FunctionRepository functions,
                                               com.platform.persistence.jpa.repository.SkillRepository skills,
                                               AgentToolGrantRepository grants, AgentKnowledgeBaseLinkRepository links,
                                               AgentSubagentEdgeRepository edges, EnvironmentRepository environments,
                                               KbUploadStorageService uploads, ObjectMapper objectMapper,
                                               ObjectProvider<AgentRelationsService> agentRelations,
                                               ObjectProvider<KbSourceReconciler> kbSourceReconciler,
                                               ObjectProvider<ModelConfigRefs> modelConfigRefs) {
        return new DefinitionRepositories(
                agents != null ? agents : mock(AgentRepository.class),
                tools != null ? tools : mock(ToolRepository.class),
                kbs != null ? kbs : mock(KnowledgeBaseRepository.class),
                kbSources != null ? kbSources : mock(KbSourceRepository.class),
                functions != null ? functions : mock(FunctionRepository.class),
                skills != null ? skills : mock(com.platform.persistence.jpa.repository.SkillRepository.class),
                grants != null ? grants : mock(AgentToolGrantRepository.class),
                links != null ? links : mock(AgentKnowledgeBaseLinkRepository.class),
                edges != null ? edges : mock(AgentSubagentEdgeRepository.class),
                environments != null ? environments : mock(EnvironmentRepository.class),
                mock(VectorDatabaseConnectionRepository.class),
                mock(RerankerConnectionRepository.class),
                uploads != null ? uploads : mock(KbUploadStorageService.class),
                objectMapper != null ? objectMapper : new ObjectMapper(),
                TestProviders.empty(), agentRelations, kbSourceReconciler, modelConfigRefs);
    }

    public static DefinitionTypeRegistry registry(DefinitionRepositories repos) {
        return DefinitionTypeRegistry.of(
                new StateVariablesDefinitionType(mock(com.platform.persistence.jpa.repository.StateVariableDeclarationRepository.class), repos.objectMapper),
                new VariableSchemaDefinitionType(mock(com.platform.persistence.jpa.repository.EnvironmentVariableRepository.class),
                        mock(com.platform.application.crypto.AesGcmCipher.class), repos.objectMapper),
                new ProjectSettingsDefinitionType(repos.environments, repos.agents, repos.objectMapper),
                new ToolDefinitionType(repos),
                new KnowledgeBaseDefinitionType(repos),
                new FunctionDefinitionType(repos),
                new SkillDefinitionType(repos),
                new AgentDefinitionType(repos));
    }
}
