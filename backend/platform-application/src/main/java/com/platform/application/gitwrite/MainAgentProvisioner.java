package com.platform.application.gitwrite;

import com.platform.application.definition.ProjectSettingsDefinitionType;
import com.platform.application.gitwrite.GitChangeProposalService.NewAgentInput;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The environment's main ("Oracle") agent: returns it, adopting or auto-provisioning one when
 * {@code environments.main_agent_id} isn't set yet, and declares it in {@code project.yaml}.
 *
 * <p>{@link DeclarationChangeService} and {@link ProjectSettingsDefinitionType} are optional (absent in
 * plain unit tests: {@code project.yaml} is then not written) and resolved on use.
 */
@Service
public class MainAgentProvisioner {

    private static final Logger log = LoggerFactory.getLogger(MainAgentProvisioner.class);

    /**
     * Slug (what {@link DefinitionWriteService#slugify} derives from {@link #ORACLE_AGENT_NAME}, so
     * it must stay lowercase-alnum-hyphen) and display name of the auto-provisioned entry agent.
     */
    private static final String ORACLE_AGENT_SLUG = "oracle";
    private static final String ORACLE_AGENT_NAME = "Oracle";
    private static final String ORACLE_DEFAULT_DESCRIPTION =
            "The environment's single, always-present entry agent. Every inbound conversation starts "
                    + "here — configure Oracle's tools, knowledge bases, and delegatable subagents to shape "
                    + "what it answers directly versus hands off.";
    private static final String ORACLE_DEFAULT_INSTRUCTIONS =
            "You are Oracle, the primary entry point for this environment. Understand what the user "
                    + "needs, answer directly when you can, and delegate to a more specialized subagent when "
                    + "one is configured and better suited to the request.";

    private final AgentRepository agentRepository;
    private final EnvironmentRepository environmentRepository;
    private final DefinitionWriteService writes;
    private final AgentDefinitionWriter agents;
    private final ObjectProvider<DeclarationChangeService> declarationChanges;
    private final ObjectProvider<ProjectSettingsDefinitionType> projectSettingsType;

    MainAgentProvisioner(AgentRepository agentRepository, EnvironmentRepository environmentRepository,
                         DefinitionWriteService writes, AgentDefinitionWriter agents,
                         ObjectProvider<DeclarationChangeService> declarationChanges,
                         ObjectProvider<ProjectSettingsDefinitionType> projectSettingsType) {
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.writes = writes;
        this.agents = agents;
        this.declarationChanges = declarationChanges;
        this.projectSettingsType = projectSettingsType;
    }

    /**
     * Returns this environment's designated main ("Oracle") agent, auto-provisioning one with
     * sensible defaults if {@code environments.main_agent_id} isn't set yet. Only called from
     * explicit write/runtime entry points (project/environment create, conversation start, runtime
     * interact/session create — all POSTs), never from a read endpoint.
     *
     * <p>Resolution order: (1) the environment's current {@code mainAgentId}, if already set — the
     * fast, common-case path once Oracle exists; (2) an existing agent slugged {@code oracle} in
     * this environment, if one happens to already exist (e.g. hand-authored in git, or left over
     * from a partially-failed earlier provisioning attempt) — adopted rather than duplicated; (3)
     * otherwise, a brand-new agent is proposed via the exact same
     * {@link AgentDefinitionWriter#proposeNewAgent} path a user-initiated create would use (slug
     * {@code oracle}, name "Oracle", a sensible default system prompt, the project's default chat
     * model if any), so an auto-provisioned Oracle is indistinguishable from one created by hand.
     *
     * <p><b>Callers, and who is responsible for best-effort-vs-authoritative semantics</b>: this
     * method itself always either returns a real id or throws — it never silently swallows a
     * failure. The two <em>eager</em> call sites ({@code ProjectService.create},
     * {@code EnvironmentService.create}) are expected to catch and log rather than propagate
     * (a fresh project commonly has no git provider installation yet, so a git write here routinely
     * fails there — expected, not a bug). The <em>lazy</em> call sites
     * ({@code ChatExecutionService.startConversationForEnvironment},
     * {@code VoiceflowCompatService.resolveAgentId}) deliberately let a failure propagate — there is
     * no agent left to route the conversation to if Oracle truly cannot be provisioned there.
     */
    public UUID getOrCreateMainAgent(UUID environmentId, String actorPrincipalId) {
        EnvironmentEntity environment = writes.requireEnvironment(environmentId);
        if (environment.getMainAgentId() != null) {
            return environment.getMainAgentId();
        }

        Optional<AgentEntity> existingOracle = agentRepository.findByEnvironmentIdAndSlug(environmentId, ORACLE_AGENT_SLUG);
        if (existingOracle.isPresent()) {
            UUID id = existingOracle.get().getId();
            environment.setMainAgentId(id);
            environmentRepository.save(environment);
            declareMainAgent(environmentId, ORACLE_AGENT_SLUG, actorPrincipalId);
            return id;
        }

        NewEntityResult result = agents.proposeNewAgent(
                environmentId,
                new NewAgentInput(ORACLE_AGENT_NAME, ORACLE_DEFAULT_DESCRIPTION, ORACLE_DEFAULT_INSTRUCTIONS,
                        null, List.of(), List.of(), null, null, null),
                actorPrincipalId);
        if (!DefinitionWriteService.written(result.changeResult())) {
            throw new IllegalStateException(
                    "Could not auto-provision the environment's main (Oracle) agent: " + result.changeResult());
        }
        environment.setMainAgentId(result.id());
        environmentRepository.save(environment);
        declareMainAgent(environmentId, ORACLE_AGENT_SLUG, actorPrincipalId);
        return result.id();
    }

    /**
     * Declares the environment's main agent in {@code project.yaml} (git or gitless) when it is set at
     * creation. Best effort: the main agent is already set in the database; a failed write (e.g. no
     * git host reachable yet) is logged and the next explicit main-agent change writes the file.
     */
    private void declareMainAgent(UUID environmentId, String slug, String actorPrincipalId) {
        DeclarationChangeService declarations = declarationChanges.getIfAvailable();
        ProjectSettingsDefinitionType projectSettings = projectSettingsType.getIfAvailable();
        if (declarations == null || projectSettings == null) {
            return;
        }
        try {
            declarations.propose(environmentId, projectSettings.toParsed(slug), "Declare main agent " + slug, actorPrincipalId);
        } catch (RuntimeException e) {
            log.warn("Could not write project.yaml for environment {}: {}", environmentId, e.getMessage());
        }
    }
}
