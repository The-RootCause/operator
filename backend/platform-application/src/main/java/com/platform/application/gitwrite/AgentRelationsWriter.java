package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.AgentRelations;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * An agent's relations (tool grants, knowledge-base links, subagent edges,
 * {@code allow_human_handoff}) through the same change path as every other agent edit: agent.yaml is
 * re-serialized with the desired relations ({@link AgentDefinitionWriter#agentYaml}) and written with a
 * compare-and-swap on the agent's current blob sha (git host, or the gitless virtual repository).
 * <ul>
 *   <li>direct commit: the join rows are updated and the agent is anchored to the new commit;</li>
 *   <li>pull request (protected git environment): the served rows stay as they are (the agent is
 *       marked pending); they change when the merge is synced;</li>
 *   <li>stale base: nothing changes.</li>
 * </ul>
 */
@Service
public class AgentRelationsWriter {

    private final AgentRepository agentRepository;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;
    private final AgentDefinitionWriter agents;

    AgentRelationsWriter(AgentRepository agentRepository, ObjectMapper objectMapper, DefinitionWriteService writes,
                         AgentDefinitionWriter agents) {
        this.agentRepository = agentRepository;
        this.objectMapper = objectMapper;
        this.writes = writes;
        this.agents = agents;
    }

    public ChangeProposalResult proposeAgentRelationsChange(
            UUID environmentId, UUID agentId, AgentRelations desired, String actorPrincipalId) {
        AgentEntity agent = requireAgent(environmentId, agentId);
        Target target = writes.target(environmentId);

        String yamlContent = agents.agentYaml(agent, desired);
        ChangeProposalResult result = writes.write(target, agent.getFilePath(), yamlContent, agent.getSourceBlobSha(),
                "Update agent " + agent.getSlug() + " relations via platform UI", actorPrincipalId, "agent", agent.getId(),
                objectMapper.valueToTree(agents.relationsOf(agent)));
        DefinitionRow row = DefinitionRow.of(agent, agentRepository);
        if (result instanceof ChangeProposalResult.DirectCommit direct) {
            row.anchor(direct);
            agent.setUpdatedAt(Instant.now());
            row.save().run();
            agents.applyRelations(agent, desired);
        } else if (result instanceof ChangeProposalResult.PullRequest pr) {
            row.markPending(pr.prUrl());
            row.save().run();
        }
        return result;
    }

    /** The agent's current relations in git-canonical form. */
    public AgentRelations currentRelations(UUID environmentId, UUID agentId) {
        return agents.relationsOf(requireAgent(environmentId, agentId));
    }

    private AgentEntity requireAgent(UUID environmentId, UUID agentId) {
        return agentRepository.findById(agentId)
                .filter(a -> a.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Agent not found in environment: " + agentId));
    }
}
