package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedProjectSettings;
import com.platform.sync.definition.DefinitionKinds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code project.yaml} ⇄ the environment's settings: {@code main_agent} (slug) ⇄
 * {@code environments.main_agent_id}. A slug naming no agent of the environment is skipped (logged)
 * and the current main agent stays; there is no "clear" — an environment always keeps a main agent.
 */
@Component
public class ProjectSettingsDefinitionType extends SingletonDefinitionType {

    private static final Logger log = LoggerFactory.getLogger(ProjectSettingsDefinitionType.class);

    private final EnvironmentRepository environments;
    private final AgentRepository agents;

    public ProjectSettingsDefinitionType(EnvironmentRepository environments, AgentRepository agents, ObjectMapper objectMapper) {
        super(DefinitionKinds.PROJECT, objectMapper);
        this.environments = environments;
        this.agents = agents;
    }

    @Override
    public Optional<ParsedEntity> current(UUID environmentId) {
        return environments.findById(environmentId)
                .map(EnvironmentEntity::getMainAgentId)
                .flatMap(agents::findById)
                .map(agent -> toParsed(agent.getSlug()));
    }

    public ParsedProjectSettings toParsed(String mainAgentSlug) {
        return new ParsedProjectSettings(kind().documentId(), kind().path(), null, mainAgentSlug);
    }

    @Override
    public void apply(UUID environmentId, ParsedEntity parsedEntity) {
        String slug = ((ParsedProjectSettings) parsedEntity).mainAgent();
        if (slug == null) {
            return;
        }
        EnvironmentEntity environment = environments.findById(environmentId).orElse(null);
        if (environment == null) {
            return;
        }
        Optional<UUID> agentId = agents.findByEnvironmentIdAndSlug(environmentId, slug).map(AgentEntity::getId);
        if (agentId.isEmpty()) {
            log.info("project.yaml main_agent '{}' names no agent of environment {} — main agent unchanged", slug, environmentId);
            return;
        }
        if (!Objects.equals(environment.getMainAgentId(), agentId.get())) {
            environment.setMainAgentId(agentId.get());
            environments.save(environment);
        }
    }

}
