package com.platform.application.chat;

import com.platform.application.function.FunctionHookService;
import com.platform.domain.Agent;
import com.platform.domain.EnvironmentScope;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Read-side lookups shared by {@link ConversationStarter} and {@link HopLoopRunner}: an agent's
 * domain record and SSE reference, an environment's audit/webhook scope, and the (lazily resolved)
 * {@link FunctionHookService} behind the synchronous {@code conversation.started} /
 * {@code turn.started} hooks.
 */
@Component
public class ChatContextLookup {

    private static final Logger log = LoggerFactory.getLogger(ChatContextLookup.class);

    private final AgentRepository agentRepository;
    private final AgentMapper agentMapper;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    /** Lazy: the functions runtime depends on chat-adjacent services. */
    private final ObjectProvider<FunctionHookService> functionHookService;

    public ChatContextLookup(AgentRepository agentRepository, AgentMapper agentMapper,
                             EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                             ObjectProvider<FunctionHookService> functionHookService) {
        this.agentRepository = agentRepository;
        this.agentMapper = agentMapper;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.functionHookService = functionHookService;
    }

    /** The conversation.started / turn.started hook runner, or {@code null} when unavailable. */
    FunctionHookService functionHooks() {
        try {
            return functionHookService == null ? null : functionHookService.getIfAvailable();
        } catch (RuntimeException e) {
            log.warn("Function hooks unavailable: {}", e.toString());
            return null;
        }
    }

    Agent loadAgent(UUID agentId) {
        if (agentId == null) {
            return null;
        }
        return agentRepository.findById(agentId).map(agentMapper::toDomain).orElse(null);
    }

    /** {@code {id, slug, name}} of {@code agent} (all {@code null} for a missing agent), as SSE events carry it. */
    static Map<String, Object> agentRefMap(Agent agent) {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("id", agent == null || agent.id() == null ? null : agent.id().toString());
        ref.put("slug", agent == null ? null : agent.slug());
        ref.put("name", agent == null ? null : agent.name());
        return ref;
    }

    EnvironmentContext environmentContextFor(UUID environmentId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new IllegalArgumentException("Environment not found: " + environmentId));
        ProjectEntity project = projectRepository.findById(environment.getProjectId())
                .orElseThrow(() -> new IllegalArgumentException("Project not found: " + environment.getProjectId()));
        EnvironmentScope scope = new EnvironmentScope(project.getOrganizationId(), project.getId(), environment.getId());
        return new EnvironmentContext(scope, environment.getBranchName());
    }
}
