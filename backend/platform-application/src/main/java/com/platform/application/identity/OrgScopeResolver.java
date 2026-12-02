package com.platform.application.identity;

import com.platform.persistence.jpa.repository.ApiKeyRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves the owning organization of any org-scoped resource id, for platform-api's org-access
 * enforcement ({@code OrgAccess}). Empty = the resource doesn't exist (callers answer 404, exactly
 * as they do for "exists but you're not a member", so ids can't be probed across orgs).
 */
@Service
public class OrgScopeResolver {

    private final OrganizationRepository organizationRepository;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ConversationRepository conversationRepository;
    private final SyncConflictRepository syncConflictRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository;
    private final RerankerConnectionRepository rerankerConnectionRepository;
    /** Functions (docs/functions.md). */
    private final FunctionRunRepository functionRunRepository;
    private final ModelConnectionRepository modelConnectionRepository;

    public OrgScopeResolver(OrganizationRepository organizationRepository, ProjectRepository projectRepository,
                            EnvironmentRepository environmentRepository, KnowledgeBaseRepository knowledgeBaseRepository,
                            ConversationRepository conversationRepository, SyncConflictRepository syncConflictRepository,
                            ApiKeyRepository apiKeyRepository,
                            VectorDatabaseConnectionRepository vectorDatabaseConnectionRepository,
                            RerankerConnectionRepository rerankerConnectionRepository,
                            FunctionRunRepository functionRunRepository,
                            ModelConnectionRepository modelConnectionRepository) {
        this.functionRunRepository = functionRunRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.vectorDatabaseConnectionRepository = vectorDatabaseConnectionRepository;
        this.rerankerConnectionRepository = rerankerConnectionRepository;
        this.organizationRepository = organizationRepository;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.conversationRepository = conversationRepository;
        this.syncConflictRepository = syncConflictRepository;
        this.apiKeyRepository = apiKeyRepository;
    }

    public Optional<UUID> org(UUID orgId) {
        return orgId == null ? Optional.empty() : organizationRepository.findById(orgId).map(o -> o.getId());
    }

    public Optional<UUID> ofProject(UUID projectId) {
        return projectId == null ? Optional.empty() : projectRepository.findById(projectId).map(p -> p.getOrganizationId());
    }

    public Optional<UUID> ofEnvironment(UUID envId) {
        return envId == null ? Optional.empty()
                : environmentRepository.findById(envId).flatMap(e -> ofProject(e.getProjectId()));
    }

    public Optional<UUID> ofKnowledgeBase(UUID kbId) {
        return kbId == null ? Optional.empty()
                : knowledgeBaseRepository.findById(kbId).flatMap(kb -> ofEnvironment(kb.getEnvironmentId()));
    }

    public Optional<UUID> ofConversation(UUID conversationId) {
        return conversationId == null ? Optional.empty()
                : conversationRepository.findById(conversationId).flatMap(c -> ofEnvironment(c.getEnvironmentId()));
    }

    public Optional<UUID> ofFunctionRun(UUID runId) {
        return runId == null ? Optional.empty()
                : functionRunRepository.findById(runId).flatMap(r -> ofEnvironment(r.getEnvironmentId()));
    }

    public Optional<UUID> ofConflict(UUID conflictId) {
        return conflictId == null ? Optional.empty()
                : syncConflictRepository.findById(conflictId).flatMap(c -> ofEnvironment(c.getEnvironmentId()));
    }

    public Optional<UUID> ofVectorDatabase(UUID vectorDatabaseId) {
        return vectorDatabaseId == null ? Optional.empty()
                : vectorDatabaseConnectionRepository.findById(vectorDatabaseId).flatMap(v -> ofProject(v.getProjectId()));
    }

    public Optional<UUID> ofReranker(UUID rerankerId) {
        return rerankerId == null ? Optional.empty()
                : rerankerConnectionRepository.findById(rerankerId).flatMap(r -> ofProject(r.getProjectId()));
    }

    /** Language-model connection ({@code /api/v1/model-connections/{modelConnectionId}}) → its project's org. */
    public Optional<UUID> ofModelConnection(UUID modelConnectionId) {
        return modelConnectionId == null ? Optional.empty()
                : modelConnectionRepository.findById(modelConnectionId).flatMap(c -> ofProject(c.getProjectId()));
    }

    public Optional<UUID> ofApiKey(UUID apiKeyId) {
        return apiKeyId == null ? Optional.empty() : apiKeyRepository.findById(apiKeyId).map(k -> k.getOrganizationId());
    }
}
