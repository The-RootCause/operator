package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.AgentRelationsService;
import com.platform.application.knowledge.KbSourceReconciler;
import com.platform.application.knowledge.KbUploadStorageService;
import com.platform.application.knowledge.KnowledgeVectorCleanupService;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The collaborators the {@link DefinitionType} implementations share — one bean, so a type's
 * constructor stays a single argument and a test can build every type from one set of mocks
 * ({@code new DefinitionRepositories(...)}). Optional services (vector cleanup, relation and source
 * reconcilers, model refs) are {@link ObjectProvider}s resolved at use; their accessors return null
 * when the bean is absent.
 */
@Component
public class DefinitionRepositories {

    public final AgentRepository agents;
    public final ToolRepository tools;
    public final KnowledgeBaseRepository knowledgeBases;
    public final KbSourceRepository kbSources;
    public final FunctionRepository functions;
    public final SkillRepository skills;
    public final AgentToolGrantRepository grants;
    public final AgentKnowledgeBaseLinkRepository kbLinks;
    public final AgentSubagentEdgeRepository edges;
    public final EnvironmentRepository environments;
    public final VectorDatabaseConnectionRepository vectorDatabases;
    public final RerankerConnectionRepository rerankers;
    public final KbUploadStorageService uploads;
    public final ObjectMapper objectMapper;

    private final ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup;
    /** Resolved at use: the relations service depends back on the definition types. */
    private final ObjectProvider<AgentRelationsService> agentRelations;
    private final ObjectProvider<KbSourceReconciler> kbSourceReconciler;
    private final ObjectProvider<ModelConfigRefs> modelConfigRefs;

    public DefinitionRepositories(AgentRepository agents, ToolRepository tools, KnowledgeBaseRepository knowledgeBases,
                                  KbSourceRepository kbSources, FunctionRepository functions,
                                  SkillRepository skills, AgentToolGrantRepository grants,
                                  AgentKnowledgeBaseLinkRepository kbLinks, AgentSubagentEdgeRepository edges,
                                  EnvironmentRepository environments, VectorDatabaseConnectionRepository vectorDatabases,
                                  RerankerConnectionRepository rerankers, KbUploadStorageService uploads, ObjectMapper objectMapper,
                                  ObjectProvider<KnowledgeVectorCleanupService> vectorCleanup,
                                  ObjectProvider<AgentRelationsService> agentRelations,
                                  ObjectProvider<KbSourceReconciler> kbSourceReconciler,
                                  ObjectProvider<ModelConfigRefs> modelConfigRefs) {
        this.agents = agents;
        this.tools = tools;
        this.knowledgeBases = knowledgeBases;
        this.kbSources = kbSources;
        this.functions = functions;
        this.skills = skills;
        this.grants = grants;
        this.kbLinks = kbLinks;
        this.edges = edges;
        this.environments = environments;
        this.vectorDatabases = vectorDatabases;
        this.rerankers = rerankers;
        this.uploads = uploads;
        this.objectMapper = objectMapper;
        this.vectorCleanup = vectorCleanup;
        this.agentRelations = agentRelations;
        this.kbSourceReconciler = kbSourceReconciler;
        this.modelConfigRefs = modelConfigRefs;
    }

    public KnowledgeVectorCleanupService vectorCleanup() {
        return vectorCleanup.getIfAvailable();
    }

    public AgentRelationsService agentRelations() {
        return agentRelations.getIfAvailable();
    }

    public KbSourceReconciler kbSourceReconciler() {
        return kbSourceReconciler.getIfAvailable();
    }

    public ModelConfigRefs modelConfigRefs() {
        return modelConfigRefs.getIfAvailable();
    }

    public UUID projectIdOf(UUID environmentId) {
        return environments.findById(environmentId)
                .map(EnvironmentEntity::getProjectId).orElse(null);
    }

    /** A model config reference (slug or id) resolved inside the project; null when it names nothing there. */
    public UUID resolveModelConfigRef(UUID projectId, String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        ModelConfigRefs refs = modelConfigRefs();
        if (refs != null) {
            return refs.resolveId(projectId, ref).orElse(null);
        }
        try {
            return UUID.fromString(ref.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
